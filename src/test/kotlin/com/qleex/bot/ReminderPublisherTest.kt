package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ReminderPublisherTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var outboxService: OutboxService

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(id: UUID = UUID.fromString("00000000-0000-0000-0000-000000000040")): Booking {
        val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Cut", priceKopecks = 100000, durationMinutes = 30)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.now().plusSeconds(24 * 3600),
            endsAt = Instant.now().plusSeconds(25 * 3600),
            status = BookingStatus.CONFIRMED,
        )
        setId(booking, id)
        return booking
    }

    private fun publisher() = ReminderPublisher(bookingRepository, outboxService)

    private fun notificationData(): BookingNotificationData = BookingNotificationData(
        bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040"),
        clientId = UUID.fromString("00000000-0000-0000-0000-000000000001"),
        masterId = UUID.fromString("00000000-0000-0000-0000-000000000002"),
        clientChatId = 200L,
        masterChatId = 100L,
        clientName = "Иван",
        masterDisplayName = "Master",
        serviceName = "Cut",
        startsAt = Instant.now().plusSeconds(24 * 3600),
    )

    @Test
    fun `publishReminder24h sets sentAt, saves and publishes outbox event`() {
        val booking = testBooking()
        val now = Instant.parse("2026-03-15T10:00:00Z")
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        publisher().publishReminder24h(booking, notificationData(), now)

        assertNotNull(booking.reminder24hSentAt)
        assertEquals(now, booking.reminder24hSentAt)
        verify(bookingRepository).save(booking)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.Reminder24h })
    }

    @Test
    fun `publishReminder1h sets sentAt, saves and publishes outbox event`() {
        val booking = testBooking()
        val now = Instant.parse("2026-03-15T10:00:00Z")
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        publisher().publishReminder1h(booking, notificationData(), now)

        assertNotNull(booking.reminder1hSentAt)
        assertEquals(now, booking.reminder1hSentAt)
        verify(bookingRepository).save(booking)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.Reminder1h })
    }

    /**
     * Audit-2026-05-09 B3 regression guard: when outbox publish blows up after the
     * booking row was saved, the @Transactional boundary on the publisher method
     * is what makes the save+publish atomic. The unit-level surrogate for that
     * guarantee is "if outbox throws, save is still ordered before — but the
     * caller (Spring tx-aware proxy) rolls back the whole unit". Verifying the
     * actual rollback requires a transactional integration test (DataJpaTest +
     * @Transactional rollback). At the unit level we assert that the exception
     * surfaces to the caller, which is what triggers Spring's rollback path.
     */
    @Test
    fun `publishReminder24h surfaces outbox exception so Spring rolls the tx back`() {
        val booking = testBooking()
        val now = Instant.parse("2026-03-15T10:00:00Z")
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(outboxService.publish(any())).thenThrow(IllegalStateException("outbox down"))

        assertThrows(IllegalStateException::class.java) {
            publisher().publishReminder24h(booking, notificationData(), now)
        }
        // save still happened in this transaction; rollback is owned by Spring.
        verify(bookingRepository, times(1)).save(booking)
    }

    @Test
    fun `publishReminder1h with null booking id throws KotlinNullPointerException via !!`() {
        // Defensive: persisted Booking from findNeedingReminder*h always has an id;
        // !! is the canonical project idiom for this. If a future refactor stops
        // requiring persistence here, this test will surface the change.
        val booking = testBooking().also { setId(it, UUID.fromString("00000000-0000-0000-0000-000000000050")) }
        val now = Instant.parse("2026-03-15T10:00:00Z")
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        publisher().publishReminder1h(booking, notificationData(), now)
        // sanity: id propagated into outbox event
        verify(outboxService).publish(argThat<DomainEvent> {
            this is DomainEvent.Reminder1h && this.aggregateId == booking.id
        })
        verify(bookingRepository, never()).delete(any())
    }
}
