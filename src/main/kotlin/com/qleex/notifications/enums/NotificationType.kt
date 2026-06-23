package com.qleex.notifications.enums

import com.qleex.retention.enums.SuppressionCategory

/**
 * Stage 5 — every NotificationType now carries its suppression classification
 * as enum fields. This is the canonical source for "what is this event's
 * tier", checked by `NotificationDispatchService` on every outbound call.
 *
 * Three tiers (see plan §STAGE 5 confirmed-decisions and acceptance-criteria):
 *
 *  - **T1 floor** — `isSuppressible=false`. Bypasses category opt-out + quiet
 *    hours; channel-off is still respected (algorithm step 2 fires first).
 *    Transactional booking events + support tickets. Security alerts
 *    (NEW_DEVICE_LOGIN etc.) go via the lifecycle path entirely — they never
 *    reach dispatch.
 *
 *  - **T2 near-transactional** — `isSuppressible=true, canSuppressByQuietHours
 *    =false, suppressionCategory=null`. Channel-off applies; category opt-out
 *    + quiet hours do NOT. REMINDER_24H and WAITLIST_AVAILABLE — silent drop
 *    would cause no-shows / lost slots; user explicitly initiated them.
 *
 *  - **T3 marketing/soft** — `isSuppressible=true, canSuppressByQuietHours
 *    =true, suppressionCategory != null` (sometimes). All gates apply.
 *
 * Adding a new NotificationType forces explicit classification by the
 * exhaustive `init` block — the JVM refuses to load the enum if a value is
 * not classified. See `NotificationTypeClassificationTest`.
 */
enum class NotificationType(
    val isSuppressible: Boolean,
    val canSuppressByQuietHours: Boolean,
    val suppressionCategory: SuppressionCategory?,
) {
    // ── T1 floor — transactional booking events ─────────────────────────────
    BOOKING_CREATED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    BOOKING_CONFIRMED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    BOOKING_CANCELLED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    BOOKING_COMPLETED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    BOOKING_NO_SHOW(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    BOOKING_RESCHEDULED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    AUTO_NO_SHOW(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    AUTO_COMPLETED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),

    // ── T2 near-transactional — bypass quiet hours + category opt-out ───────
    // Silent drop here causes no-shows / lost slots. Channel-off still applies.
    REMINDER_24H(isSuppressible = true, canSuppressByQuietHours = false, suppressionCategory = null),
    WAITLIST_AVAILABLE(isSuppressible = true, canSuppressByQuietHours = false, suppressionCategory = null),
    CHAT_MESSAGE(isSuppressible = true, canSuppressByQuietHours = false, suppressionCategory = null),

    // ── Deprecated — kept for historical rows in `notifications` table ──────
    @Deprecated("1h reminder cadence dropped 2026-05-22. Kept for historical rows.")
    REMINDER_1H(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),

    // ── T1 floor — support tickets ──────────────────────────────────────────
    TICKET_REPLY_ADDED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    TICKET_RESOLVED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),
    TICKET_REOPENED(isSuppressible = false, canSuppressByQuietHours = false, suppressionCategory = null),

    // ── T3 soft — channel-level opt-out only (no category yet) ──────────────
    REVIEW_CREATED(isSuppressible = true, canSuppressByQuietHours = true, suppressionCategory = null),
    REVIEW_REPLY(isSuppressible = true, canSuppressByQuietHours = true, suppressionCategory = null),
    TIP_RECEIVED(isSuppressible = true, canSuppressByQuietHours = true, suppressionCategory = null),

    // #11 склад — a material crossed below its low-stock threshold. Operational soft alert to the
    // master (in-app inbox only); quiet-hours-suppressible (no 3am pings), no marketing category.
    LOW_STOCK(isSuppressible = true, canSuppressByQuietHours = true, suppressionCategory = null),

    // ── T3 marketing — category opt-out + quiet hours apply ─────────────────
    REBOOK_REMINDER(
        isSuppressible = true,
        canSuppressByQuietHours = true,
        suppressionCategory = SuppressionCategory.REBOOK_REMINDERS,
    ),

    // Post-visit review prompt (C1). Quiet-hours applies (no 3am pings — the
    // scheduler leaves review_request_sent_at NULL on a quiet-hours drop and
    // retries next tick); category opt-out via REVIEW_REQUESTS.
    REVIEW_REQUEST(
        isSuppressible = true,
        canSuppressByQuietHours = true,
        suppressionCategory = SuppressionCategory.REVIEW_REQUESTS,
    ),
}
