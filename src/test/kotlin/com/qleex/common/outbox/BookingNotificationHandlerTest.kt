package com.qleex.common.outbox

import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingNotificationHandlerTest {

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var objectMapper: ObjectMapper

    private lateinit var handler: BookingNotificationHandler

    private val sampleData = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = UUID.randomUUID(),
        clientId = UUID.randomUUID(),
        masterDisplayName = "Master",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    @BeforeEach
    fun setUp() {
        handler = BookingNotificationHandler(notificationService, objectMapper)
    }

    private val reviewReplyData = ReviewReplyEventData(
        reviewId = UUID.randomUUID(),
        clientId = UUID.randomUUID(),
        clientChatId = 456L,
        masterDisplayName = "Master",
        serviceName = "Haircut",
    )

    @Test
    fun `supportedTypes returns all 18 event types`() {
        val types = handler.supportedTypes()

        assertEquals(18, types.size)
        assertEquals(
            setOf(
                DomainEventType.BOOKING_CREATED,
                DomainEventType.BOOKING_CONFIRMED,
                DomainEventType.BOOKING_CANCELLED,
                DomainEventType.BOOKING_COMPLETED,
                DomainEventType.BOOKING_NO_SHOW,
                DomainEventType.BOOKING_RESCHEDULED,
                DomainEventType.AUTO_NO_SHOW,
                DomainEventType.AUTO_COMPLETED,
                DomainEventType.REMINDER_24H,
                DomainEventType.REMINDER_1H,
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
    fun `handle BOOKING_CREATED calls notifyMasterNewBooking`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CREATED, "{}")

        verify(notificationService).notifyMasterNewBooking(sampleData)
    }

    @Test
    fun `handle BOOKING_CONFIRMED calls notifyClientBookingConfirmed`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CONFIRMED, "{}")

        verify(notificationService).notifyClientBookingConfirmed(sampleData)
    }

    @Test
    fun `handle BOOKING_CANCELLED calls notifyBookingCancelled`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_CANCELLED, "{}")

        verify(notificationService).notifyBookingCancelled(sampleData)
    }

    @Test
    fun `handle AUTO_NO_SHOW calls notifyAutoNoShow`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.AUTO_NO_SHOW, "{}")

        verify(notificationService).notifyAutoNoShow(sampleData)
    }

    @Test
    fun `handle REMINDER_24H calls notifyReminder with 24`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.REMINDER_24H, "{}")

        verify(notificationService).notifyReminder(sampleData, 24)
    }

    @Test
    fun `handle REMINDER_1H calls notifyReminder with 1`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.REMINDER_1H, "{}")

        verify(notificationService).notifyReminder(sampleData, 1)
    }

    @Test
    fun `handle BOOKING_COMPLETED calls notifyClientBookingCompleted`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_COMPLETED, "{}")

        verify(notificationService).notifyClientBookingCompleted(sampleData)
    }

    @Test
    fun `handle BOOKING_NO_SHOW calls notifyMasterBookingNoShow`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.BOOKING_NO_SHOW, "{}")

        verify(notificationService).notifyMasterBookingNoShow(sampleData)
    }

    @Test
    fun `handle AUTO_COMPLETED calls notifyClientBookingCompleted`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.AUTO_COMPLETED, "{}")

        verify(notificationService).notifyClientBookingCompleted(sampleData)
    }

    @Test
    fun `handle REVIEW_CREATED calls notifyMasterNewReview`() {
        whenever(objectMapper.readValue(eq("{}"), eq(BookingNotificationData::class.java))).thenReturn(sampleData)

        handler.handle(DomainEventType.REVIEW_CREATED, "{}")

        verify(notificationService).notifyMasterNewReview(sampleData)
    }

    @Test
    fun `handle REVIEW_REPLY calls notifyClientReviewReply`() {
        whenever(objectMapper.readValue(eq("{}"), eq(ReviewReplyEventData::class.java))).thenReturn(reviewReplyData)

        handler.handle(DomainEventType.REVIEW_REPLY, "{}", UUID.randomUUID())

        verify(notificationService).notifyClientReviewReply(reviewReplyData)
    }

    @Test
    fun `handle TIP_RECEIVED calls notifyMasterTipReceived`() {
        val tipData = TipEventData(
            tipPaymentId = UUID.randomUUID(),
            bookingId = UUID.randomUUID(),
            masterId = UUID.randomUUID(),
            masterChatId = 123L,
            clientName = "Client",
            amountRubles = 500,
            serviceName = "Haircut",
        )
        whenever(objectMapper.readValue(eq("{}"), eq(TipEventData::class.java))).thenReturn(tipData)

        handler.handle(DomainEventType.TIP_RECEIVED, "{}", UUID.randomUUID())

        verify(notificationService).notifyMasterTipReceived(tipData)
    }
}
