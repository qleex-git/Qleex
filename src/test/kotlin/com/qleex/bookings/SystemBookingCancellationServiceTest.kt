package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class SystemBookingCancellationServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var bookingFundingReversalService: BookingFundingReversalService

    @Mock lateinit var outboxService: OutboxService

    private val fixedInstant = Instant.parse("2026-03-23T12:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)
    private lateinit var service: SystemBookingCancellationService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId1 = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val bookingId2 = UUID.fromString("00000000-0000-0000-0000-000000000041")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT, telegramClientChatId = 123L)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 456L)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(
        id: UUID,
        status: BookingStatus = BookingStatus.PENDING,
        master: MasterProfile = testMasterProfile(),
        service: MasterService = testMasterService(master),
    ): Booking {
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2026-03-25T10:00:00Z"),
            endsAt = Instant.parse("2026-03-25T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, id)
        return booking
    }

    @BeforeEach
    fun setUp() {
        service = SystemBookingCancellationService(
            bookingRepository, bookingFundingReversalService, outboxService, fixedClock,
        )
    }

    @Test
    fun `cancelsBookings — sets canonical fields on cancellable bookings`() {
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        val booking = testBooking(bookingId1, BookingStatus.PENDING)

        val result = service.cancelBookings(listOf(booking), "Test reason")

        assertEquals(1, result.size)
        assertEquals(bookingId1, result[0])
        assertEquals(BookingStatus.CANCELLED, booking.status)
        assertEquals(CancelledBy.SYSTEM, booking.cancelledBy)
        assertEquals("Test reason", booking.cancelReason)
        assertEquals(fixedInstant, booking.updatedAt)
    }

    @Test
    fun `skipsAlreadyCancelled — ignores non-cancellable bookings`() {
        val cancelled = testBooking(bookingId1, BookingStatus.CANCELLED)
        val completed = testBooking(bookingId2, BookingStatus.COMPLETED)

        val result = service.cancelBookings(listOf(cancelled, completed), "Test reason")

        assertEquals(0, result.size)
        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `reversesFunding — calls BookingFundingReversalService for each cancelled booking`() {
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        val b1 = testBooking(bookingId1, BookingStatus.PENDING)
        val b2 = testBooking(bookingId2, BookingStatus.CONFIRMED)

        service.cancelBookings(listOf(b1, b2), "Reason")

        verify(bookingFundingReversalService).reverse(eq(b1), eq(CancelledBy.SYSTEM), eq(false))
        verify(bookingFundingReversalService).reverse(eq(b2), eq(CancelledBy.SYSTEM), eq(false))
    }

    @Test
    fun `publishesOutboxEvent — publishes BookingCancelled event for each cancelled booking`() {
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        val booking = testBooking(bookingId1, BookingStatus.CONFIRMED)

        service.cancelBookings(listOf(booking), "Reason")

        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.BookingCancelled && this.aggregateId == bookingId1
        })
    }
}
