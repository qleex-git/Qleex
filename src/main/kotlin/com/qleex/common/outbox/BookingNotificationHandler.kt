package com.qleex.common.outbox

import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.reviews.dto.ReviewReplyEventData
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class BookingNotificationHandler(
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.BOOKING_NO_SHOW,
        DomainEventType.AUTO_NO_SHOW,
        DomainEventType.REMINDER_24H,
        DomainEventType.REMINDER_1H,
        DomainEventType.REVIEW_CREATED,
        DomainEventType.REVIEW_REPLY,
    )

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        if (type == DomainEventType.REVIEW_REPLY) {
            val data = objectMapper.readValue(payload, ReviewReplyEventData::class.java)
            notificationService.notifyClientReviewReply(data)
            return
        }
        handle(type, payload)
    }

    override fun handle(type: DomainEventType, payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        when (type) {
            DomainEventType.BOOKING_CREATED -> notificationService.notifyMasterNewBooking(data)
            DomainEventType.BOOKING_CONFIRMED -> notificationService.notifyClientBookingConfirmed(data)
            DomainEventType.BOOKING_CANCELLED -> notificationService.notifyBookingCancelled(data)
            DomainEventType.AUTO_NO_SHOW -> notificationService.notifyAutoNoShow(data)
            DomainEventType.REMINDER_24H -> notificationService.notifyReminder(data, 24)
            DomainEventType.BOOKING_COMPLETED -> notificationService.notifyClientBookingCompleted(data)
            DomainEventType.BOOKING_NO_SHOW -> notificationService.notifyMasterBookingNoShow(data)
            DomainEventType.REMINDER_1H -> notificationService.notifyReminder(data, 1)
            DomainEventType.REVIEW_CREATED -> {} // Consumed by notification inbox (future batch)
            else -> {}
        }
    }
}
