package com.qleex.common.outbox

import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BirthdayGreetingEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.payments.dto.TipEventData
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
    )

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        if (type == DomainEventType.REVIEW_REPLY) {
            val data = objectMapper.readValue(payload, ReviewReplyEventData::class.java)
            notificationService.notifyClientReviewReply(data)
            return
        }
        if (type == DomainEventType.BOOKING_RESCHEDULED) {
            val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
            notificationService.notifyBookingRescheduled(data)
            return
        }
        if (type == DomainEventType.TIP_RECEIVED) {
            val data = objectMapper.readValue(payload, TipEventData::class.java)
            notificationService.notifyMasterTipReceived(data)
            return
        }
        if (type == DomainEventType.RECURRING_SERIES_CANCELLED) {
            val data = objectMapper.readValue(payload, RecurringSeriesEventData::class.java)
            notificationService.notifyRecurringSeriesCancelled(data)
            return
        }
        if (type == DomainEventType.DAILY_SUMMARY) {
            val data = objectMapper.readValue(payload, DailySummaryEventData::class.java)
            notificationService.notifyDailySummary(data)
            return
        }
        if (type == DomainEventType.AFTERCARE_SENT) {
            val data = objectMapper.readValue(payload, AftercareEventData::class.java)
            notificationService.notifyAftercare(data)
            return
        }
        if (type == DomainEventType.BIRTHDAY_GREETING) {
            val data = objectMapper.readValue(payload, BirthdayGreetingEventData::class.java)
            notificationService.notifyBirthdayToClient(data)
            notificationService.notifyBirthdayToMaster(data)
            return
        }
        if (type == DomainEventType.ABANDONED_BOOKING_RECOVERY) {
            val data = objectMapper.readValue(payload, AbandonedBookingRecoveryEventData::class.java)
            notificationService.notifyAbandonedBookingRecovery(data)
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
            DomainEventType.AUTO_COMPLETED -> notificationService.notifyClientBookingCompleted(data)
            DomainEventType.BOOKING_NO_SHOW -> notificationService.notifyMasterBookingNoShow(data)
            DomainEventType.REMINDER_1H -> notificationService.notifyReminder(data, 1)
            DomainEventType.REVIEW_CREATED -> notificationService.notifyMasterNewReview(data)
            else -> {}
        }
    }
}
