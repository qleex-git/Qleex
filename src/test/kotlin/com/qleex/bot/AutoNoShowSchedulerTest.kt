package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AutoNoShowSchedulerTest {

    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var outboxService: OutboxService

    private lateinit var scheduler: AutoNoShowScheduler

    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT, telegramClientChatId = 200L)
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER, telegramClientChatId = 100L)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(id: UUID = UUID.randomUUID()): Booking {
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
        )
        setId(booking, id)
        return booking
    }

    @BeforeEach
    fun setUp() {
        scheduler = AutoNoShowScheduler(bookingRepository, outboxService)
    }

    @Test
    fun `markNoShows changes CONFIRMED to NO_SHOW and notifies`() {
        val booking = testBooking()
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.markNoShows()

        assertEquals(BookingStatus.NO_SHOW, booking.status)
        verify(bookingRepository).save(booking)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.AutoNoShow })
    }

    @Test
    fun `markNoShows does nothing when no bookings found`() {
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any()))
            .thenReturn(emptyList())

        scheduler.markNoShows()

        verify(bookingRepository, never()).save(any<Booking>())
        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `markNoShows processes multiple bookings`() {
        val booking1 = testBooking(UUID.fromString("00000000-0000-0000-0000-000000000041"))
        val booking2 = testBooking(UUID.fromString("00000000-0000-0000-0000-000000000042"))
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any()))
            .thenReturn(listOf(booking1, booking2))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.markNoShows()

        assertEquals(BookingStatus.NO_SHOW, booking1.status)
        assertEquals(BookingStatus.NO_SHOW, booking2.status)
        verify(bookingRepository, times(2)).save(any<Booking>())
        verify(outboxService, times(2)).publish(argThat<DomainEvent> { this is DomainEvent.AutoNoShow })
    }
}
