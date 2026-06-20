package com.qleex.common.outbox

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bot.NotificationService
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BirthdayGreetingEventData
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import com.qleex.notifications.dispatch.DomainEventDispatchClassifier
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.enums.NotificationChannel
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
    // Stage 5 — gates the Telegram leg for suppressible events
    // (BIRTHDAY_GREETING, AFTERCARE_SENT, DAILY_SUMMARY,
    // ABANDONED_BOOKING_RECOVERY, REVIEW_*, TIP_RECEIVED — quiet-hours
    // + per-category opt-out where applicable). Channel = TELEGRAM is
    // always-on today (not user-toggleable), so channel-off step is a
    // no-op; the gain is quiet-hours + category enforcement for
    // cross-timezone recipients and per-category opt-outs.
    private val notificationDispatchService: NotificationDispatchService,
) : DomainEventHandler {

    override fun supportedTypes() = setOf(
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
    )

    override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        // Wave 2b.5 — each branch wraps the notify call in `dedup.onceForUser`
        // so an outbox retry doesn't re-emit the Telegram messages. The
        // marker user is the representative recipient (the user that would
        // see the message if the handler only ran one side). The dedup
        // check ignores the marker — it gates the entire (event, TELEGRAM)
        // pair.
        //
        // Stage 5 — every branch ALSO consults [shouldSendTelegram] (a
        // dispatch gate for the TELEGRAM channel). T1 floor passes through
        // automatically; suppressible events drop when the user opted out
        // of the category or is inside their quiet-hours window. Helper
        // is extracted to keep the branch bodies small.
        when (type) {
            DomainEventType.REVIEW_REPLY -> {
                val data = objectMapper.readValue(payload, ReviewReplyEventData::class.java)
                if (!shouldSendTelegram(data.clientId, type)) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    notificationService.notifyClientReviewReply(data)
                }
            }
            DomainEventType.BOOKING_RESCHEDULED -> {
                val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
                if (!shouldSendTelegram(data.clientId, type)) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    notificationService.notifyBookingRescheduled(data)
                }
            }
            DomainEventType.BOOKING_MOVED -> {
                val data = objectMapper.readValue(payload, BookingMovedEventData::class.java)
                val clientId = data.clientId
                // Master-initiated → only the client is notified, and only if the master
                // chose to (notifyClient). Without a clientId there is no recipient.
                if (!data.notifyClient || clientId == null) return
                if (!shouldSendTelegram(clientId, type)) return
                dedup.onceForUser(outboxEventId, clientId, type.name) {
                    notificationService.notifyBookingMoved(data)
                }
            }
            DomainEventType.TIP_RECEIVED -> {
                val data = objectMapper.readValue(payload, TipEventData::class.java)
                if (!shouldSendTelegram(data.masterId, type)) return
                dedup.onceForUser(outboxEventId, data.masterId, type.name) {
                    notificationService.notifyMasterTipReceived(data)
                }
            }
            DomainEventType.RECURRING_SERIES_CANCELLED -> {
                val data = objectMapper.readValue(payload, RecurringSeriesEventData::class.java)
                if (!shouldSendTelegram(data.clientId, type)) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    notificationService.notifyRecurringSeriesCancelled(data)
                }
            }
            DomainEventType.DAILY_SUMMARY -> {
                val data = objectMapper.readValue(payload, DailySummaryEventData::class.java)
                if (!shouldSendTelegram(data.masterId, type)) return
                dedup.onceForUser(outboxEventId, data.masterId, type.name) {
                    notificationService.notifyDailySummary(data)
                }
            }
            DomainEventType.AFTERCARE_SENT -> {
                val data = objectMapper.readValue(payload, AftercareEventData::class.java)
                if (!shouldSendTelegram(data.clientId, type)) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    notificationService.notifyAftercare(data)
                }
            }
            DomainEventType.BIRTHDAY_GREETING -> {
                val data = objectMapper.readValue(payload, BirthdayGreetingEventData::class.java)
                // Both client + master are recipients — gate each
                // independently. The dedup wraps both legs because the
                // (event, TELEGRAM) pair is the dedup key.
                val sendClient = shouldSendTelegram(data.clientId, type)
                val sendMaster = shouldSendTelegram(data.masterId, type)
                if (!sendClient && !sendMaster) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    if (sendClient) notificationService.notifyBirthdayToClient(data)
                    if (sendMaster) notificationService.notifyBirthdayToMaster(data)
                }
            }
            DomainEventType.ABANDONED_BOOKING_RECOVERY -> {
                val data = objectMapper.readValue(payload, AbandonedBookingRecoveryEventData::class.java)
                if (!shouldSendTelegram(data.clientId, type)) return
                dedup.onceForUser(outboxEventId, data.clientId, type.name) {
                    notificationService.notifyAbandonedBookingRecovery(data)
                }
            }
            else -> handleBookingEvent(type, payload, outboxEventId)
        }
    }

    /**
     * Stage 5 — TELEGRAM-channel dispatch gate. Returns true if the
     * notification should be sent (decision = SEND); false if dropped
     * (channel-off, category opt-out, or inside a quiet-hours window).
     *
     * Channel-off for TELEGRAM is a no-op today (the user cannot disable
     * the Telegram channel via prefs UI) — but the same gate runs for
     * future-proofing. Category opt-out + quiet-hours are the meaningful
     * gates here, especially for cross-timezone recipients (e.g. a NY
     * client of a Moscow master receives a 09:00-Moscow birthday Telegram
     * at 02:00 local — quiet-hours drop closes that hole).
     */
    private fun shouldSendTelegram(userId: UUID, type: DomainEventType): Boolean {
        val c = DomainEventDispatchClassifier.classify(type.name)
        val decision = notificationDispatchService.shouldDispatchPolicy(
            userId = userId,
            channel = NotificationChannel.TELEGRAM,
            isSuppressible = c.isSuppressible,
            canSuppressByQuietHours = c.canSuppressByQuietHours,
            suppressionCategory = c.suppressionCategory,
            typeLabel = type.name,
        )
        return decision == NotificationDispatchService.Decision.SEND
    }

    override fun handle(type: DomainEventType, payload: String) {
        // Legacy 2-arg entry point retained for the DomainEventHandler
        // interface contract; new code uses the 3-arg variant so the dedup
        // helper can key on the outbox event id. Production routes through
        // OutboxProcessingService which always supplies outboxEventId.
    }

    private fun handleBookingEvent(type: DomainEventType, payload: String, outboxEventId: UUID) {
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

            DomainEventType.REMINDER_24H -> data.clientId

            else -> return
        }
        // Stage 5 — TELEGRAM dispatch gate. T1 floor (BOOKING_*) passes
        // through unconditionally; REVIEW_CREATED is T3 + null-category
        // (channel-level opt-out only) so quiet-hours apply for it on
        // the Telegram leg.
        if (!shouldSendTelegram(markerUserId, type)) return
        dedup.onceForUser(outboxEventId, markerUserId, type.name) {
            when (type) {
                DomainEventType.BOOKING_CREATED -> notificationService.notifyMasterNewBooking(data)
                DomainEventType.BOOKING_CONFIRMED -> notificationService.notifyClientBookingConfirmed(data)
                DomainEventType.BOOKING_CANCELLED -> notificationService.notifyBookingCancelled(data)
                DomainEventType.AUTO_NO_SHOW -> notificationService.notifyAutoNoShow(data)
                DomainEventType.REMINDER_24H -> notificationService.notifyReminder(data, 24)
                DomainEventType.BOOKING_COMPLETED -> notificationService.notifyClientBookingCompleted(data)
                DomainEventType.AUTO_COMPLETED -> notificationService.notifyClientBookingCompleted(data)
                DomainEventType.BOOKING_NO_SHOW -> notificationService.notifyMasterBookingNoShow(data)
                DomainEventType.REVIEW_CREATED -> notificationService.notifyMasterNewReview(data)
                else -> {}
            }
        }
    }
}
