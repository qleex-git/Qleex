package com.qleex.common.outbox

import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingNotificationHandlerTest {

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var objectMapper: ObjectMapper

    @Mock lateinit var dedup: TelegramDeliveryDedup

    private lateinit var handler: BookingNotificationHandler

    private val aggregateId = UUID.randomUUID()
    private val masterId = UUID.randomUUID()
    private val clientId = UUID.randomUUID()

    private val sampleData = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = masterId,
        clientId = clientId,
        masterDisplayName = "Master",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    private val reviewReplyData = ReviewReplyEventData(
        reviewId = UUID.randomUUID(),
        clientId = clientId,
        clientChatId = 456L,
        masterDisplayName = "Master",
        serviceName = "Haircut",
    )

    private val movedData = BookingMovedEventData(
        bookingId = aggregateId,
        oldStartsAt = Instant.parse("2026-06-01T10:00:00Z"),
        oldEndsAt = Instant.parse("2026-06-01T11:00:00Z"),
        newStartsAt = Instant.parse("2026-06-01T14:00:00Z"),
        newEndsAt = Instant.parse("2026-06-01T15:00:00Z"),
        notifyClient = true,
        clientId = clientId,
        masterId = masterId,
        masterDisplayName = "Master",
        serviceName = "Haircut",
        masterTimezone = "Europe/Moscow",
        masterChatId = 123L,
        clientChatId = 456L,
    )

    private val dispatchService: com.qleex.notifications.dispatch.NotificationDispatchService = mock {
        // Stage 5 — default SEND so existing tests keep passing; per-test
        // overrides cover drop paths (quiet-hours / category opt-out).
        on { shouldDispatchPolicy(any(), any(), any(), any(), org.mockito.kotlin.anyOrNull(), any()) }
            .thenReturn(com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND)
    }

    @BeforeEach
    fun setUp() {
        handler = BookingNotificationHandler(notificationService, objectMapper, dedup, dispatchService)
        // Wave 2b.5 — default the dedup helper to "no prior delivery"
        // (return true + invoke the lambda). Individual tests can override
        // the stub to simulate an already-delivered event. lenient()
        // because `supportedTypes()` and a couple of router tests don't
        // touch the dedup path.
        Mockito.lenient().`when`(dedup.onceForUser(any(), any(), any(), any())).thenAnswer { inv ->
            (inv.arguments[3] as () -> Unit).invoke()
            true
        }
    }

    @Test
    fun `supportedTypes returns all 18 event types`() {
        val types = handler.supportedTypes()

        // 2026-05-22: was 18 then 17 (dropped REMINDER_1H). 2026-06: +BOOKING_MOVED → 18.
        assertEquals(18, types.size)
        assertEquals(
            setOf(
                DomainEventType.BOOKING_CREATED,
                DomainEventType.BOOKING_CONFIRMED,
                DomainEventType.BOOKING_CANCELLED,
                DomainEventType.BOOKING_COMPLETED,
                DomainEventType.BOOKING_NO_SHOW,
                DomainEventType.BOOKING_RESCHEDULED,
                DomainEventType.BOOKING_MOVED,
                DomainEventType.AUTO_NO_SHOW,
                DomainEventType.AUTO_COMPLETED,
                DomainEventType.REMINDER_24H,
                DomainEventType.REVIEW_CREATED,
                DomainEventType.REVIEW_REPLY,
                DomainEventType.TIP_RECEIVED,
                DomainEventType.RECURRING_SERIES_CANCELLED,
                DomainEventType.DAILY_SUMMARY,
                DomainEventType.AFTERCARE_SENT,
                DomainEventType.BIRTHDAY_GREETING,
                DomainEventType.ABANDONED_BOOKING_RECOVERY,
            ),
            types,
        )
    }

    @Test
    fun `handle BOOKING_CREATED calls notifyMasterNewBooking through dedup`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(masterId), eq("BOOKING_CREATED"), any())
        verify(notificationService).notifyMasterNewBooking(sampleData)
    }

    @Test
    fun `handle BOOKING_MOVED notifies the client when notifyClient is true`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingMovedEventData::class.java))).thenReturn(movedData)

        handler.handle(DomainEventType.BOOKING_MOVED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("BOOKING_MOVED"), any())
        verify(notificationService).notifyBookingMoved(movedData)
    }

    @Test
    fun `handle BOOKING_MOVED skips notification when notifyClient is false`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingMovedEventData::class.java)))
            .thenReturn(movedData.copy(notifyClient = false))

        handler.handle(DomainEventType.BOOKING_MOVED, "{}", aggregateId)

        verify(notificationService, never()).notifyBookingMoved(any())
    }

    @Test
    fun `handle BOOKING_CONFIRMED routes marker user to client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CONFIRMED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("BOOKING_CONFIRMED"), any())
        verify(notificationService).notifyClientBookingConfirmed(sampleData)
    }

    @Test
    fun `handle BOOKING_CANCELLED routes marker by cancelledBy`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CANCELLED, "{}", aggregateId)

        // cancelledBy defaults to null in sampleData → not CLIENT → falls
        // through to data.clientId branch. The handler's recipient logic
        // matches BookingPushNotificationHandler.resolveRecipients.
        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("BOOKING_CANCELLED"), any())
        verify(notificationService).notifyBookingCancelled(sampleData)
    }

    @Test
    fun `handle AUTO_NO_SHOW routes marker to master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.AUTO_NO_SHOW, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(masterId), eq("AUTO_NO_SHOW"), any())
        verify(notificationService).notifyAutoNoShow(sampleData)
    }

    @Test
    fun `handle REMINDER_24H notifies through dedup with client marker`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.REMINDER_24H, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("REMINDER_24H"), any())
        verify(notificationService).notifyReminder(sampleData, 24)
    }

    // REMINDER_1H test removed 2026-05-22 — 1h reminder cadence dropped.
    // The REMINDER_24H test above covers the surviving reminder.

    @Test
    fun `handle BOOKING_COMPLETED routes to client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_COMPLETED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("BOOKING_COMPLETED"), any())
        verify(notificationService).notifyClientBookingCompleted(sampleData)
    }

    @Test
    fun `handle BOOKING_NO_SHOW routes to master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_NO_SHOW, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(masterId), eq("BOOKING_NO_SHOW"), any())
        verify(notificationService).notifyMasterBookingNoShow(sampleData)
    }

    @Test
    fun `handle AUTO_COMPLETED routes to client`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.AUTO_COMPLETED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(clientId), eq("AUTO_COMPLETED"), any())
        verify(notificationService).notifyClientBookingCompleted(sampleData)
    }

    @Test
    fun `handle REVIEW_CREATED routes to master`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.REVIEW_CREATED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(masterId), eq("REVIEW_CREATED"), any())
        verify(notificationService).notifyMasterNewReview(sampleData)
    }

    @Test
    fun `handle REVIEW_REPLY routes to client through dedup`() {
        whenever(objectMapper.readValue(eq("{}"), eq(ReviewReplyEventData::class.java))).thenReturn(reviewReplyData)

        handler.handle(DomainEventType.REVIEW_REPLY, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(reviewReplyData.clientId), eq("REVIEW_REPLY"), any())
        verify(notificationService).notifyClientReviewReply(reviewReplyData)
    }

    @Test
    fun `handle TIP_RECEIVED routes to master through dedup`() {
        val tipData = TipEventData(
            tipPaymentId = UUID.randomUUID(),
            bookingId = UUID.randomUUID(),
            masterId = masterId,
            masterChatId = 123L,
            clientName = "Client",
            amountRubles = 500,
            serviceName = "Haircut",
        )
        whenever(objectMapper.readValue(eq("{}"), eq(TipEventData::class.java))).thenReturn(tipData)

        handler.handle(DomainEventType.TIP_RECEIVED, "{}", aggregateId)

        verify(dedup).onceForUser(eq(aggregateId), eq(masterId), eq("TIP_RECEIVED"), any())
        verify(notificationService).notifyMasterTipReceived(tipData)
    }

    @Test
    fun `dedup skip short-circuits the notify call`() {
        // Wave 2b.5 — verify the retry-replay guard: when the dedup helper
        // reports a prior delivery, the notify path must not fire even
        // though the handler was invoked again.
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)
        whenever(dedup.onceForUser(any(), any(), any(), any())).thenReturn(false)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}", aggregateId)

        verify(notificationService, never()).notifyMasterNewBooking(any())
    }
}
