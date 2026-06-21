package com.qleex.waitlist

import com.qleex.bookings.BookingService
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.dto.SlotDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.lock.SchedulerLockService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.users.entity.User
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Batch 4 #12 Инкр.3 — race-safe one-tap claim of an OFFERED waitlist slot.
 */
class WaitlistClaimServiceTest {

    private val repository: WaitlistEntryRepository = mock()
    private val slotAvailabilityService: SlotAvailabilityService = mock()
    private val bookingService: BookingService = mock()
    private val lockService: SchedulerLockService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-06-22T10:00:00Z"), ZoneOffset.UTC)
    private val service = WaitlistClaimService(repository, slotAvailabilityService, bookingService, lockService, meterRegistry, clock)

    @BeforeEach
    fun stubLock() {
        // Run the locked block inline and propagate its exceptions, mirroring the real withLock
        // try/finally; the lock-busy (null) path is exercised separately.
        whenever(lockService.withLock<BookingDto>(any(), any(), any())).thenAnswer { inv ->
            inv.getArgument<() -> BookingDto>(2).invoke()
        }
    }

    private val clientId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val entryId = UUID.fromString("00000000-0000-0000-0000-0000000000e1")
    private val date = LocalDate.of(2026, 6, 25)

    private fun user(id: UUID = clientId): User = mock { on { this.id } doReturn id }

    private fun entry(
        status: WaitlistEntryStatus = WaitlistEntryStatus.OFFERED,
        offerExpiresAt: Instant? = Instant.parse("2026-06-22T12:00:00Z"),
        ownerId: UUID = clientId,
        from: LocalTime? = null,
        to: LocalTime? = null,
    ): WaitlistEntry {
        val client: User = mock { on { this.id } doReturn ownerId }
        val master: MasterProfile = mock {
            on { id } doReturn masterId
            on { timezone } doReturn "Europe/Moscow"
        }
        val svc: MasterService = mock { on { id } doReturn serviceId }
        return mock {
            on { this.client } doReturn client
            on { this.status } doReturn status
            on { this.offerExpiresAt } doReturn offerExpiresAt
            on { this.master } doReturn master
            on { this.service } doReturn svc
            on { desiredDate } doReturn date
            on { desiredTimeFrom } doReturn from
            on { desiredTimeTo } doReturn to
        }
    }

    private fun slot(hour: Int) = SlotDto(
        startsAt = date.atTime(hour, 0).atZone(ZoneOffset.UTC).toInstant(),
        endsAt = date.atTime(hour, 30).atZone(ZoneOffset.UTC).toInstant(),
    )

    private fun stubSlots(vararg slots: SlotDto) {
        whenever(slotAvailabilityService.getAvailableSlots(eq(masterId), eq(date), eq(listOf(serviceId)), anyOrNull()))
            .thenReturn(slots.toList())
    }

    @Test
    fun `claims the first available slot and books the client`() {
        val e = entry()
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)
        stubSlots(slot(10), slot(11))
        val booking: BookingDto = mock()
        whenever(bookingService.createBooking(any(), any(), anyOrNull(), anyOrNull())).thenReturn(booking)

        val result = service.claim(user(), entryId)

        assertSame(booking, result)
        assertEquals(1.0, meterRegistry.counter("waitlist.claim", "result", "booked").count())
    }

    @Test
    fun `retries the next slot when the first loses the gist race`() {
        val e = entry()
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)
        stubSlots(slot(10), slot(11))
        val booking: BookingDto = mock()
        whenever(bookingService.createBooking(any(), any(), anyOrNull(), anyOrNull()))
            .thenThrow(BusinessRuleException("Это время уже занято. Попробуйте другой слот"))
            .thenReturn(booking)

        val result = service.claim(user(), entryId)

        assertSame(booking, result)
        verify(bookingService, times(2)).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `throws SLOT_TAKEN when nothing is available`() {
        val e = entry()
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)
        stubSlots()

        val ex = assertThrows(BusinessRuleException::class.java) { service.claim(user(), entryId) }

        assertEquals("SLOT_TAKEN", ex.details?.get("reason"))
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("waitlist.claim", "result", "slot_taken").count())
    }

    @Test
    fun `rejects when the entry is not OFFERED`() {
        val e = entry(status = WaitlistEntryStatus.ACTIVE)
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)

        val ex = assertThrows(BusinessRuleException::class.java) { service.claim(user(), entryId) }

        assertEquals("NOT_OFFERED", ex.details?.get("reason"))
    }

    @Test
    fun `rejects when the offer has expired`() {
        // offerExpiresAt is before the fixed clock (10:00).
        val e = entry(offerExpiresAt = Instant.parse("2026-06-22T09:00:00Z"))
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)

        val ex = assertThrows(BusinessRuleException::class.java) { service.claim(user(), entryId) }

        assertEquals("EXPIRED", ex.details?.get("reason"))
        assertEquals(1.0, meterRegistry.counter("waitlist.claim", "result", "expired").count())
    }

    @Test
    fun `contention (lock busy) yields a retry-later error and no booking`() {
        // Override the passthrough stub: the per-entry lock is held by a concurrent claim.
        whenever(lockService.withLock<BookingDto>(any(), any(), any())).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) { service.claim(user(), entryId) }

        assertEquals("CLAIM_IN_PROGRESS", ex.details?.get("reason"))
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `rejects a claim from a different client as not-found`() {
        val e = entry(ownerId = UUID.randomUUID())
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(e)

        assertThrows(NotFoundException::class.java) { service.claim(user(), entryId) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }
}
