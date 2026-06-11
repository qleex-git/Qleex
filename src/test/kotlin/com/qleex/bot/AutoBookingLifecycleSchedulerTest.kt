package com.qleex.bot

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.PaymentAction
import com.qleex.payments.PaymentService
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AutoBookingLifecycleSchedulerTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var paymentService: PaymentService

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var auditService: AuditService

    private lateinit var scheduler: AutoBookingLifecycleScheduler
    private val meterRegistry = SimpleMeterRegistry()

    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT, telegramClientChatId = 200L)
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER, telegramMasterChatId = 100L)
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    // Clock fixed at 2025-06-01T14:00:00Z (3 hours after booking end)
    private val clockTime = Instant.parse("2025-06-01T14:00:00Z")
    private val clock = Clock.fixed(clockTime, ZoneOffset.UTC)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(
        id: UUID = UUID.randomUUID(),
        status: BookingStatus = BookingStatus.CONFIRMED,
        startsAt: Instant = Instant.parse("2025-06-01T10:00:00Z"),
        endsAt: Instant = Instant.parse("2025-06-01T11:00:00Z"),
    ): Booking {
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        master.platformFeePercent = BigDecimal.ZERO
        setId(master, masterId)
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, serviceId)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = service,
            startsAt = startsAt,
            endsAt = endsAt,
            status = status,
            servicePriceSnapshotKopecks = service.priceKopecks,
            depositPercentSnapshot = 20,
        )
        setId(booking, id)
        return booking
    }

    @BeforeEach
    fun setUp() {
        // B5 — use real BookingLifecycleFinalizer wired to the mock repository
        // so existing bookingRepository.save() verifications continue to work.
        // @Transactional doesn't activate in unit tests (no Spring context), but
        // the scheduler's contract is "iterate + invoke finalizer.markX"; that
        // contract is what we pin here. Integration test pins TX boundary.
        val finalizer = com.qleex.bot.BookingLifecycleFinalizer(bookingRepository)
        scheduler = AutoBookingLifecycleScheduler(
            bookingRepository,
            outboxService,
            executor,
            paymentService,
            notificationService,
            auditService,
            meterRegistry,
            clock,
            finalizer,
        )
    }

    // --- markAutoNoShows ---

    @Test
    fun `markAutoNoShows changes CONFIRMED to NO_SHOW`() {
        val booking = testBooking()
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.markAutoNoShows()

        assertEquals(BookingStatus.NO_SHOW, booking.status)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.AutoNoShow })
    }

    @Test
    fun `markAutoNoShows skips a booking that was concurrently completed (no clobber, no capture)`() {
        // Scheduler read it as CONFIRMED, but by the locked re-read the master had
        // already marked it COMPLETED. Must NOT overwrite to NO_SHOW nor capture.
        val staleConfirmed = testBooking(status = BookingStatus.CONFIRMED)
        val freshCompleted = testBooking(id = staleConfirmed.id!!, status = BookingStatus.COMPLETED)
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any(), any()))
            .thenReturn(listOf(staleConfirmed))
        whenever(bookingRepository.findByIdForUpdate(staleConfirmed.id!!))
            .thenReturn(java.util.Optional.of(freshCompleted))

        scheduler.markAutoNoShows()

        assertEquals(BookingStatus.COMPLETED, freshCompleted.status) // unchanged
        verify(bookingRepository, never()).save(any<Booking>())
        verify(paymentService, never()).resolveNoShowAction(any())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `markAutoNoShows does nothing when no bookings found`() {
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any(), any()))
            .thenReturn(emptyList())

        scheduler.markAutoNoShows()

        verify(bookingRepository, never()).save(any<Booking>())
    }

    @Test
    fun `markAutoNoShows processes multiple bookings`() {
        val b1 = testBooking(UUID.fromString("00000000-0000-0000-0000-000000000041"))
        val b2 = testBooking(UUID.fromString("00000000-0000-0000-0000-000000000042"))
        whenever(bookingRepository.findByStatusAndEndsAtBefore(eq(BookingStatus.CONFIRMED), any(), any()))
            .thenReturn(listOf(b1, b2))
        whenever(bookingRepository.findByIdForUpdate(b1.id!!)).thenReturn(java.util.Optional.of(b1))
        whenever(bookingRepository.findByIdForUpdate(b2.id!!)).thenReturn(java.util.Optional.of(b2))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.markAutoNoShows()

        assertEquals(BookingStatus.NO_SHOW, b1.status)
        assertEquals(BookingStatus.NO_SHOW, b2.status)
        verify(bookingRepository, times(2)).save(any<Booking>())
        verify(outboxService, times(2)).publish(argThat<DomainEvent> { this is DomainEvent.AutoNoShow })
    }

    // --- sendArrivalReminders ---

    @Test
    fun `sendArrivalReminders sends notification and sets flag`() {
        val booking = testBooking()
        whenever(bookingRepository.findConfirmedNeedingArrivalReminder(any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.sendArrivalReminders()

        verify(notificationService).notifyMasterArrivalReminder(any())
        assertEquals(clockTime, booking.arrivedReminderSentAt)
        verify(bookingRepository).save(booking)
        assertEquals(1.0, meterRegistry.counter("bookings.arrival_reminder_sent").count())
    }

    @Test
    fun `sendArrivalReminders does nothing when empty`() {
        whenever(bookingRepository.findConfirmedNeedingArrivalReminder(any(), any()))
            .thenReturn(emptyList())

        scheduler.sendArrivalReminders()

        verify(notificationService, never()).notifyMasterArrivalReminder(any())
    }

    // --- sendCompleteReminders ---

    @Test
    fun `sendCompleteReminders sends notification and sets flag`() {
        val booking = testBooking(status = BookingStatus.CLIENT_ARRIVED)
        whenever(bookingRepository.findArrivedNeedingCompleteReminder(any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.sendCompleteReminders()

        verify(notificationService).notifyMasterCompleteReminder(any())
        assertEquals(clockTime, booking.completeReminderSentAt)
        verify(bookingRepository).save(booking)
        assertEquals(1.0, meterRegistry.counter("bookings.complete_reminder_sent").count())
    }

    // --- autoCompleteFromArrived ---

    @Test
    fun `autoCompleteFromArrived completes CLIENT_ARRIVED bookings`() {
        val booking = testBooking(status = BookingStatus.CLIENT_ARRIVED)
        whenever(bookingRepository.findArrivedForAutoComplete(any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }

        scheduler.autoCompleteFromArrived()

        assertEquals(BookingStatus.COMPLETED, booking.status)
        assertEquals(clockTime, booking.autoCompletedAt)
        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.AutoCompleted })
        verify(auditService).log(eq("AUTO_COMPLETED"), isNull(), eq("BOOKING"), any(), isNull(), isNull(), isNull(), isNull(), isNull())
        assertEquals(1.0, meterRegistry.counter("bookings.auto_completed", "from", "CLIENT_ARRIVED").count())
    }

    @Test
    fun `autoCompleteFromArrived does nothing when empty`() {
        whenever(bookingRepository.findArrivedForAutoComplete(any(), any()))
            .thenReturn(emptyList())

        scheduler.autoCompleteFromArrived()

        verify(bookingRepository, never()).save(any<Booking>())
    }

    // --- autoCompleteFromConfirmed ---

    @Test
    fun `autoCompleteFromConfirmed transitions CONFIRMED to CLIENT_ARRIVED and triggers payment`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findConfirmedForAutoComplete(any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenReturn(PaymentAction.NoAction)

        scheduler.autoCompleteFromConfirmed()

        // Step 1: transitions to CLIENT_ARRIVED (completion happens in autoCompleteFromArrived on next cycle)
        assertEquals(BookingStatus.CLIENT_ARRIVED, booking.status)
        verify(paymentService).resolveArrivalAction(any())
        verify(paymentService).executePaymentAction(any(), eq(PaymentAction.NoAction))
        // No AutoCompleted event yet — that fires from autoCompleteFromArrived
        verify(outboxService, never()).publish(argThat<DomainEvent> { this is DomainEvent.AutoCompleted })
        assertEquals(1.0, meterRegistry.counter("bookings.auto_arrived", "from", "CONFIRMED").count())
    }

    @Test
    fun `autoCompleteFromConfirmed stays CLIENT_ARRIVED when capture fails`() {
        val booking = testBooking(status = BookingStatus.CONFIRMED)
        whenever(bookingRepository.findConfirmedForAutoComplete(any(), any()))
            .thenReturn(listOf(booking))
        whenever(bookingRepository.findByIdForUpdate(booking.id!!)).thenReturn(java.util.Optional.of(booking))
        whenever(bookingRepository.save(any<Booking>())).thenAnswer { it.arguments[0] }
        whenever(paymentService.resolveArrivalAction(any())).thenThrow(RuntimeException("capture timeout"))

        scheduler.autoCompleteFromConfirmed()

        assertEquals(BookingStatus.CLIENT_ARRIVED, booking.status)
        verify(outboxService, never()).publish(any())
        assertEquals(0.0, meterRegistry.counter("bookings.auto_completed", "from", "CONFIRMED").count())
    }

    @Test
    fun `autoCompleteFromConfirmed does nothing when empty`() {
        whenever(bookingRepository.findConfirmedForAutoComplete(any(), any()))
            .thenReturn(emptyList())

        scheduler.autoCompleteFromConfirmed()

        verify(bookingRepository, never()).save(any<Booking>())
    }
}
