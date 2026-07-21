package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.MoveBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BookingMoveServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var slotAvailabilityService: SlotAvailabilityService
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var auditService: AuditService

    // BookingReadEnrichmentService is built real (its assembleDto has default params that
    // can't be matcher-stubbed cleanly), with its sub-deps mocked — mirrors the pattern in
    // BookingServiceClientArrivedTest.
    @Mock lateinit var reviewRepository: com.qleex.reviews.repository.ReviewRepository
    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository
    @Mock lateinit var clientTagAssignmentRepository: com.qleex.clientnotes.ClientTagAssignmentRepository
    @Mock lateinit var clientCrmAssembler: com.qleex.clientnotes.ClientCrmAssembler
    @Mock lateinit var chatService: com.qleex.chat.ChatService
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var intakeFormRepository: com.qleex.intake.repository.IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: com.qleex.intake.repository.IntakeResponseRepository
    private val chatPolicy = com.qleex.chat.BookingChatPolicy()

    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private val bookingStartsAt = Instant.parse("2026-06-01T10:00:00Z")
    private val clock = Clock.fixed(Instant.parse("2026-06-01T09:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: BookingMoveService

    private fun testMasterProfile(): MasterProfile =
        MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService =
        MasterTestFixtures.masterService(master = master, id = serviceId)

    private fun testBooking(status: BookingStatus = BookingStatus.CONFIRMED): Booking {
        val master = testMasterProfile()
        val svc = testMasterService(master)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = svc,
            startsAt = bookingStartsAt,
            endsAt = bookingStartsAt.plusSeconds(svc.durationMinutes * 60L),
            status = status,
            servicePriceSnapshotKopecks = svc.priceKopecks,
            depositPercentSnapshot = 20,
        )
        TestIdHelper.setId(booking, bookingId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        val enrichment = BookingReadEnrichmentService(
            reviewRepository, clientNoteRepository, clientTagAssignmentRepository, clientCrmAssembler,
            chatService, chatPolicy, userAuthIdentityRepository, intakeFormRepository, intakeResponseRepository,
            bookingRepository, clock,
        )
        service = BookingMoveService(
            bookingRepository, slotAvailabilityService,
            enrichment, outboxService, auditService, meterRegistry,
            objectMapper, MoveIdempotencyGuard(clock), clock,
        )
        whenever(bookingRepository.saveAndFlush(any<Booking>())).thenAnswer { it.arguments[0] }
    }

    private fun moveDto(newStart: Instant, moveId: UUID = UUID.randomUUID(), validateOnly: Boolean = false) =
        MoveBookingDto(startsAt = newStart, moveId = moveId, validateOnly = validateOnly, notifyClient = true)

    @Test
    fun `move updates time, publishes BookingMoved, audits, increments counter`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        val newStart = bookingStartsAt.plusSeconds(1800)

        service.moveBooking(masterUser, bookingId, moveDto(newStart))

        assertEquals(newStart, booking.startsAt)
        assertEquals(newStart.plusSeconds(booking.service.durationMinutes * 60L), booking.endsAt)
        verify(bookingRepository).saveAndFlush(any<Booking>())
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.BookingMoved })
        verify(auditService).log(
            eq("BOOKING_MOVED"), eq(masterUserId), eq("BOOKING"), eq(bookingId.toString()),
            any(), isNull(), isNull(), isNull(), isNull(),
        )
        assertEquals(1.0, meterRegistry.counter("bookings.moved").count())
    }

    @Test
    fun `move resets reminder timestamps so the new time gets re-reminded`() {
        val booking = testBooking().apply {
            reminder24hSentAt = bookingStartsAt
            arrivedReminderSentAt = bookingStartsAt
            completeReminderSentAt = bookingStartsAt
        }
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))

        service.moveBooking(masterUser, bookingId, moveDto(bookingStartsAt.plusSeconds(1800)))

        assertNull(booking.reminder24hSentAt)
        assertNull(booking.arrivedReminderSentAt)
        assertNull(booking.completeReminderSentAt)
    }

    @Test
    fun `move by non-owner throws NotFound and does not mutate`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        val otherMaster = testUser(id = UUID.randomUUID(), role = Role.MASTER)

        assertThrows(NotFoundException::class.java) {
            service.moveBooking(otherMaster, bookingId, moveDto(bookingStartsAt.plusSeconds(1800)))
        }
        assertEquals(bookingStartsAt, booking.startsAt)
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `move of non-active booking throws BusinessRule`() {
        val booking = testBooking(BookingStatus.CANCELLED)
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))

        assertThrows(BusinessRuleException::class.java) {
            service.moveBooking(masterUser, bookingId, moveDto(bookingStartsAt.plusSeconds(1800)))
        }
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
    }

    @Test
    fun `validateOnly dry-run uses a non-locking read and does not mutate, publish, or audit`() {
        val booking = testBooking()
        // Dry-run must NOT take the FOR UPDATE lock — it reads via findById.
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        val newStart = bookingStartsAt.plusSeconds(1800)

        service.moveBooking(masterUser, bookingId, moveDto(newStart, validateOnly = true))

        verify(bookingRepository, never()).findByIdForUpdateWithEnrichment(any())
        verify(slotAvailabilityService).assertBookable(eq(booking.master), eq(newStart), any(), eq(bookingId), anyOrNull())
        assertEquals(bookingStartsAt, booking.startsAt)
        verify(bookingRepository, never()).saveAndFlush(any<Booking>())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `overlap rollback does not poison the moveId - a retry re-attempts the move`() {
        // Two fresh fetches: the 1st move's tx rolls back (DB reverts), so the retry re-reads a
        // booking still at the OLD time — modelled by returning a second fresh entity.
        val booking1 = testBooking()
        val booking2 = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId))
            .thenReturn(Optional.of(booking1), Optional.of(booking2))
        // First saveAndFlush clashes (rollback); the retry succeeds.
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("violates exclusion constraint no_master_double_booking"))
            .thenAnswer { it.arguments[0] }
        val newStart = bookingStartsAt.plusSeconds(1800)
        val moveId = UUID.randomUUID()

        // 1st attempt → overlap → BusinessRule (tx rolls back; moveId NOT recorded).
        assertThrows(BusinessRuleException::class.java) {
            service.moveBooking(masterUser, bookingId, moveDto(newStart, moveId))
        }
        // 2nd attempt with the SAME moveId must NOT be treated as a replay — it must apply.
        service.moveBooking(masterUser, bookingId, moveDto(newStart, moveId))

        assertEquals(newStart, booking2.startsAt)
        verify(bookingRepository, times(2)).saveAndFlush(any<Booking>())
        verify(outboxService, times(1)).publish(argThat<DomainEvent> { this is DomainEvent.BookingMoved })
    }

    @Test
    fun `idempotent replay of same moveId applies once`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        val newStart = bookingStartsAt.plusSeconds(1800)
        val moveId = UUID.randomUUID()

        service.moveBooking(masterUser, bookingId, moveDto(newStart, moveId))
        service.moveBooking(masterUser, bookingId, moveDto(newStart, moveId)) // replay

        verify(bookingRepository, times(1)).saveAndFlush(any<Booking>())
        verify(outboxService, times(1)).publish(any())
    }

    @Test
    fun `resize sets endsAt from durationMinutes, keeps start, revalidates overlap`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        // New duration ≠ current → genuine resize (not an idempotent echo).
        val currentMinutes = ((booking.endsAt.epochSecond - booking.startsAt.epochSecond) / 60).toInt()
        val newMinutes = currentMinutes + 30
        val dto = MoveBookingDto(startsAt = bookingStartsAt, moveId = UUID.randomUUID(), durationMinutes = newMinutes)

        service.moveBooking(masterUser, bookingId, dto)

        assertEquals(bookingStartsAt, booking.startsAt, "resize keeps the start time")
        assertEquals(bookingStartsAt.plusSeconds(newMinutes * 60L), booking.endsAt, "endsAt follows durationMinutes")
        verify(slotAvailabilityService).assertBookable(
            eq(booking.master), eq(bookingStartsAt), eq(bookingStartsAt.plusSeconds(newMinutes * 60L)), eq(bookingId),
            anyOrNull(),
        )
        verify(bookingRepository).saveAndFlush(any<Booking>())
    }

    @Test
    fun `resize into an occupied slot throws BusinessRule (gist 409)`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("violates exclusion constraint no_master_double_booking"))
        val currentMinutes = ((booking.endsAt.epochSecond - booking.startsAt.epochSecond) / 60).toInt()
        val dto = MoveBookingDto(startsAt = bookingStartsAt, moveId = UUID.randomUUID(), durationMinutes = currentMinutes + 60)

        assertThrows(BusinessRuleException::class.java) {
            service.moveBooking(masterUser, bookingId, dto)
        }
    }

    @Test
    fun `overlap on save throws BusinessRule`() {
        val booking = testBooking()
        whenever(bookingRepository.findByIdForUpdateWithEnrichment(bookingId)).thenReturn(Optional.of(booking))
        whenever(bookingRepository.saveAndFlush(any<Booking>()))
            .thenThrow(DataIntegrityViolationException("violates exclusion constraint no_master_double_booking"))

        assertThrows(BusinessRuleException::class.java) {
            service.moveBooking(masterUser, bookingId, moveDto(bookingStartsAt.plusSeconds(1800)))
        }
    }
}
