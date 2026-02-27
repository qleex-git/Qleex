package com.qlee.common.outbox

import com.qlee.bot.NotificationService
import com.qlee.bot.dto.BookingNotificationData
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

@Component
class BookingNotificationHandler(
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.AUTO_NO_SHOW,
        DomainEventType.REMINDER_24H,
        DomainEventType.REMINDER_1H,
    )

    override fun handle(type: DomainEventType, payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        when (type) {
            DomainEventType.BOOKING_CREATED -> notificationService.notifyMasterNewBooking(data)
            DomainEventType.BOOKING_CONFIRMED -> notificationService.notifyClientBookingConfirmed(data)
            DomainEventType.BOOKING_CANCELLED -> notificationService.notifyBookingCancelled(data)
            DomainEventType.AUTO_NO_SHOW -> notificationService.notifyAutoNoShow(data)
            DomainEventType.REMINDER_24H -> notificationService.notifyReminder(data, 24)
            DomainEventType.REMINDER_1H -> notificationService.notifyReminder(data, 1)
            else -> {}
        }
    }
}
