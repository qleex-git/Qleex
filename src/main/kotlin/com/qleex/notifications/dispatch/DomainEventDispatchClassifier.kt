package com.qleex.notifications.dispatch

import com.qleex.retention.enums.SuppressionCategory

/**
 * Stage 5 — single source of truth that maps a `DomainEventType.name`
 * string to the dispatch policy triple `(isSuppressible,
 * canSuppressByQuietHours, suppressionCategory?)`.
 *
 * Both [com.qleex.notifications.handler.BookingEmailSmsNotificationHandler]
 * (email + SMS leg) and [com.qleex.common.outbox.BookingNotificationHandler]
 * (Telegram leg) consume this — keeping a single mapping avoids drift
 * between the two channels for the same event-type.
 *
 * `dispatchCategory` is INDEPENDENT of the unsubscribe-token category
 * threaded through `processDelivery` (which defaults to REBOOK_REMINDERS
 * as the List-Unsubscribe placeholder). Reusing that default for dispatch
 * gating would silently couple unrelated event types — see Stage-5
 * review HIGH fix.
 *
 * `else -> error(...)` is intentional: a new DomainEventType added to a
 * handler's `supportedTypes()` without a classification arm must fail
 * loudly, not silently route through the marketing gate. Handler-level
 * partition tests assert exhaustivness.
 */
object DomainEventDispatchClassifier {

    data class Classification(
        val isSuppressible: Boolean,
        val canSuppressByQuietHours: Boolean,
        val suppressionCategory: SuppressionCategory?,
    )

    fun classify(eventType: String): Classification = when (eventType) {
        // ── T1 floor — transactional booking + recurring-series + reassign.
        "BOOKING_CREATED", "BOOKING_CONFIRMED", "BOOKING_CANCELLED",
        "BOOKING_COMPLETED", "BOOKING_NO_SHOW", "BOOKING_RESCHEDULED",
        "BOOKING_REASSIGNED", "BOOKING_MOVED",
        "AUTO_NO_SHOW", "AUTO_COMPLETED",
        "RECURRING_SERIES_CREATED", "RECURRING_SERIES_CANCELLED" ->
            Classification(false, false, null)

        // ── T2 near-transactional — appointment reminder. Bypass quiet hours.
        "REMINDER_24H" -> Classification(true, false, null)

        // ── T3 channel-level-only — no real category bucket, must NOT inherit
        // REBOOK_REMINDERS placeholder.
        "REVIEW_CREATED", "REVIEW_REPLY", "TIP_RECEIVED" ->
            Classification(true, true, null)

        // ── T3 with explicit category (matches SuppressionCategory enum).
        "AFTERCARE_SENT" -> Classification(true, true, SuppressionCategory.AFTERCARE_TIPS)
        "DAILY_SUMMARY" -> Classification(true, true, SuppressionCategory.DAILY_SUMMARY)
        "ABANDONED_BOOKING_RECOVERY" -> Classification(true, true, SuppressionCategory.ABANDONED_BOOKING)
        "BIRTHDAY_GREETING" -> Classification(true, true, SuppressionCategory.BIRTHDAY_MESSAGES)
        "REBOOK_REMINDER" -> Classification(true, true, SuppressionCategory.REBOOK_REMINDERS)

        // ── T2 — real-time chat, no quiet hours.
        // CHAT_MESSAGE (NotificationType, inbox side) + CHAT_MESSAGE_SENT
        // (DomainEventType, outbound side) — both names appear because
        // the inbox + dispatch surfaces evolved separately; both classify
        // identically (real-time, channel-off applies, no category).
        "CHAT_MESSAGE" -> Classification(true, false, null)
        "CHAT_MESSAGE_SENT" -> Classification(true, false, null)

        // ── T2 — high-intent user-initiated, no quiet hours.
        "WAITLIST_SLOT_AVAILABLE" -> Classification(true, false, null)

        // ── T3 — favorite milestone (master congratulations). Soft
        // engagement event, quiet-hours applies, no category bucket
        // (could be folded into REBOOK_REMINDERS если будет user toggle).
        "FAVORITE_MILESTONE" -> Classification(true, true, null)

        // ── T1 floor — gift-card activation. Transactional confirmation
        // (recipient just received a gift / paid for one) — must reach
        // them. Special case: recipient may NOT be a registered user
        // (anonymous gift, email-only delivery), so we can't even read
        // their preferences via userId. T1 floor is the right semantic
        // (always-send) + avoids the "no userId" dispatch awkwardness.
        // See GiftCardNotificationHandler.
        "GIFT_CARD_ACTIVATED" -> Classification(false, false, null)

        else -> error(
            "Stage 5: unclassified event type for dispatch: $eventType. " +
                "Add an arm to DomainEventDispatchClassifier.classify.",
        )
    }
}
