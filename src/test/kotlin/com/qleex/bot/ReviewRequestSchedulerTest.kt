package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.dispatch.NotificationDispatchService.Decision
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.reviews.ReviewPolicy
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReviewRequestSchedulerTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var dispatchService: NotificationDispatchService

    @Mock lateinit var publisher: ReviewRequestPublisher

    @Mock lateinit var chatAutoCardService: com.qleex.chat.ChatAutoCardService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: ReviewRequestScheduler

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private val now = Instant.parse("2026-03-22T14:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(bId: UUID = bookingId, cId: UUID = clientUserId): Booking {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 100L)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(master, masterProfileId)
        val clientUser = testUser(id = cId, role = Role.CLIENT, name = "Client", telegramClientChatId = 200L)
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, serviceId)
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = now.minus(Duration.ofHours(5)),
            endsAt = now.minus(Duration.ofHours(4)),
            status = BookingStatus.COMPLETED,
            bookingNumber = 42,
            completedAt = now.minus(Duration.ofHours(3)),
        )
        setId(booking, bId)
        return booking
    }

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = ReviewRequestScheduler(
            bookingRepository, notificationService, dispatchService, publisher, chatAutoCardService, executor, meterRegistry, clock,
        )
    }

    @Test
    fun `SEND decision sends the request and marks handled`() {
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any())).thenReturn(listOf(testBooking()))
        whenever(dispatchService.shouldDispatch(eq(clientUserId), eq(NotificationType.REVIEW_REQUEST), eq(NotificationChannel.TELEGRAM)))
            .thenReturn(Decision.SEND)

        scheduler.sendReviewRequests()

        verify(notificationService).notifyClientReviewRequest(any())
        verify(publisher).markHandled(eq(bookingId), eq(now))
        // C2: the in-app review card is posted with the same decision (gating lives in the service).
        verify(chatAutoCardService).postReviewCard(eq(bookingId), eq(clientUserId), eq(Decision.SEND))
    }

    @Test
    fun `quiet-hours drop leaves sent_at NULL for retry`() {
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any())).thenReturn(listOf(testBooking()))
        whenever(dispatchService.shouldDispatch(any(), any(), any())).thenReturn(Decision.DROP_QUIET_HOURS)

        scheduler.sendReviewRequests()

        // Neither delivered nor marked → next tick retries once the window passes.
        verify(notificationService, never()).notifyClientReviewRequest(any())
        verify(publisher, never()).markHandled(any(), any())
    }

    @Test
    fun `category opt-out is terminal — marked handled, not sent`() {
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any())).thenReturn(listOf(testBooking()))
        whenever(dispatchService.shouldDispatch(any(), any(), any())).thenReturn(Decision.DROP_CATEGORY_OPT_OUT)

        scheduler.sendReviewRequests()

        verify(notificationService, never()).notifyClientReviewRequest(any())
        verify(publisher, times(1)).markHandled(eq(bookingId), eq(now))
    }

    @Test
    fun `channel-off is terminal — marked handled, not sent`() {
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any())).thenReturn(listOf(testBooking()))
        whenever(dispatchService.shouldDispatch(any(), any(), any())).thenReturn(Decision.DROP_CHANNEL_OFF)

        scheduler.sendReviewRequests()

        verify(notificationService, never()).notifyClientReviewRequest(any())
        verify(publisher, times(1)).markHandled(eq(bookingId), eq(now))
    }

    @Test
    fun `notify exception is isolated — next booking still processed, failed counted`() {
        val secondClientId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val secondBookingId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any()))
            .thenReturn(listOf(testBooking(), testBooking(secondBookingId, secondClientId)))
        whenever(dispatchService.shouldDispatch(any(), any(), any())).thenReturn(Decision.SEND)
        // First booking's notify throws; the loop must continue to the second.
        whenever(notificationService.notifyClientReviewRequest(any()))
            .thenThrow(RuntimeException("telegram blip"))
            .thenAnswer { }

        scheduler.sendReviewRequests()

        // Mark-before-send (at-most-once): both bookings are marked handled BEFORE
        // their send, so the first is marked even though its notify then throws (a
        // review nudge is low-stakes — a rare miss beats a duplicate). The loop still
        // isolates the failure and processes the second; failed is counted.
        verify(notificationService, times(2)).notifyClientReviewRequest(any())
        verify(publisher, times(1)).markHandled(eq(bookingId), eq(now))
        verify(publisher, times(1)).markHandled(eq(secondBookingId), eq(now))
        assertEquals(1.0, meterRegistry.counter("review_request.failed").count())
        assertEquals(1.0, meterRegistry.counter("review_request.sent").count())
    }

    @Test
    fun `selection window is now-30d to now-2h (backlog-safe, no hard 24h lower bound)`() {
        whenever(bookingRepository.findNeedingReviewRequest(any(), any(), any())).thenReturn(emptyList())

        scheduler.sendReviewRequests()

        // windowStart = now - 30d (the review window), windowEnd = now - 2h (grace).
        verify(bookingRepository).findNeedingReviewRequest(
            eq(now.minus(ReviewPolicy.REVIEW_WINDOW_DAYS, ChronoUnit.DAYS)),
            eq(now.minus(Duration.ofHours(2))),
            any(),
        )
    }
}
