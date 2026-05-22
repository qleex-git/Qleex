package com.qleex.notifications.enums

enum class NotificationType {
    BOOKING_CREATED, BOOKING_CONFIRMED, BOOKING_CANCELLED,
    BOOKING_COMPLETED, BOOKING_NO_SHOW, BOOKING_RESCHEDULED, AUTO_NO_SHOW, AUTO_COMPLETED,
    REMINDER_24H,

    /**
     * Deprecated 2026-05-22 — 1h reminder cadence dropped. Kept for historical
     * notification rows in `notifications` table. NEW notifications are never
     * created with this type. See drop-reminder-1h-backend.md.
     */
    @Deprecated("1h reminder cadence dropped 2026-05-22. Kept for historical rows.")
    REMINDER_1H,
    REVIEW_CREATED, REVIEW_REPLY,
    TICKET_REPLY_ADDED, TICKET_RESOLVED, TICKET_REOPENED,
    TIP_RECEIVED,
    CHAT_MESSAGE,
    REBOOK_REMINDER,
    WAITLIST_AVAILABLE,
}
