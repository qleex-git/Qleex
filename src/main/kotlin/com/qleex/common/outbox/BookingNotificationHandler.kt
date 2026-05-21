package com.qleex.common.outbox

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BirthdayGreetingEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Component
class BookingNotificationHandler(
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
    // Wave 2b.5 — per-event Telegram dedup so outbox retries (Wave 2c
    // per-handler dedup + existing OutboxProcessingService all-or-nothing
    // retry) don't double-fire Telegram messages. See [TelegramDeliveryDedup]
    // kdoc for the at-least-once → exactly-once contract.
    private val dedup: TelegramDeliveryDedup,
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
        // Wave 2b.5 — each branch wraps the notify call in `dedup.onceForEvent`
        // so an outbox retry doesn't re-emit the Telegram messages. The
        // marker user is the representative recipient (the user that would
        // see the message if the handler only ran one side). The dedup
        // check ignores the marker — it gates the entire (event, TELEGRAM)
        // pair.
        when (type) {
            DomainEventType.REVIEW_REPLY -> {
                val data = objectMapper.readValue(payload, ReviewReplyEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyClientReviewReply(data)
                }
            }
            DomainEventType.BOOKING_RESCHEDULED -> {
                val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyBookingRescheduled(data)
                }
            }
            DomainEventType.TIP_RECEIVED -> {
                val data = objectMapper.readValue(payload, TipEventData::class.java)
                dedup.onceForEvent(aggregateId, data.masterId, type.name) {
                    notificationService.notifyMasterTipReceived(data)
                }
            }
            DomainEventType.RECURRING_SERIES_CANCELLED -> {
                val data = objectMapper.readValue(payload, RecurringSeriesEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyRecurringSeriesCancelled(data)
                }
            }
            DomainEventType.DAILY_SUMMARY -> {
                val data = objectMapper.readValue(payload, DailySummaryEventData::class.java)
                dedup.onceForEvent(aggregateId, data.masterId, type.name) {
                    notificationService.notifyDailySummary(data)
                }
            }
            DomainEventType.AFTERCARE_SENT -> {
                val data = objectMapper.readValue(payload, AftercareEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyAftercare(data)
                }
            }
            DomainEventType.BIRTHDAY_GREETING -> {
                val data = objectMapper.readValue(payload, BirthdayGreetingEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyBirthdayToClient(data)
                    notificationService.notifyBirthdayToMaster(data)
                }
            }
            DomainEventType.ABANDONED_BOOKING_RECOVERY -> {
                val data = objectMapper.readValue(payload, AbandonedBookingRecoveryEventData::class.java)
                dedup.onceForEvent(aggregateId, data.clientId, type.name) {
                    notificationService.notifyAbandonedBookingRecovery(data)
                }
            }
            else -> handleBookingEvent(type, payload, aggregateId)
        }
    }

    override fun handle(type: DomainEventType, payload: String) {
        // Legacy 2-arg entry point retained for the DomainEventHandler
        // interface contract; new code uses the 3-arg variant so the dedup
        // helper can key on the outbox event id. Production routes through
        // OutboxProcessingService which always supplies aggregateId.
    }

    private fun handleBookingEvent(type: DomainEventType, payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        // Pick the recipient who would see the message — same logic as
        // BookingPushNotificationHandler.resolveRecipients first entry. The
        // marker user only has to satisfy the FK; the dedup check ignores it.
        val markerUserId: UUID = when (type) {
            DomainEventType.BOOKING_CREATED,
            DomainEventType.BOOKING_NO_SHOW,
            DomainEventType.AUTO_NO_SHOW,
            DomainEventType.REVIEW_CREATED -> data.masterId

            DomainEventType.BOOKING_CONFIRMED,
            DomainEventType.BOOKING_COMPLETED,
            DomainEventType.AUTO_COMPLETED -> data.clientId

            DomainEventType.BOOKING_CANCELLED ->
                if (data.cancelledBy == CancelledBy.CLIENT) data.masterId else data.clientId

            DomainEventType.REMINDER_24H,
            DomainEventType.REMINDER_1H -> data.clientId

            else -> return
        }
        dedup.onceForEvent(aggregateId, markerUserId, type.name) {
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
}
