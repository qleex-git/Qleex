package com.qleex.notifications.delivery

/**
 * Maps a domain `eventType` (e.g. `BOOKING_CONFIRMED`) to the hyphenated email
 * template name (e.g. `booking-confirmed`) used by the `X-Qleex-Template` header,
 * the `notification.email.template{template}` metric, and the synthetic-probe
 * bucketing. Shared so engagement analytics key on the same template namespace as
 * everything else (was previously persisting the raw eventType in EmailEngagement).
 */
internal fun templateFromEventType(eventType: String): String = when (eventType) {
    "BOOKING_CREATED" -> "booking-created"
    "BOOKING_CONFIRMED" -> "booking-confirmed"
    "BOOKING_CANCELLED" -> "booking-cancelled"
    "BOOKING_COMPLETED", "AUTO_COMPLETED" -> "booking-completed"
    "BOOKING_RESCHEDULED" -> "booking-rescheduled"
    "REMINDER_24H" -> "reminder-24h"
    "REVIEW_CREATED" -> "review-created"
    else -> eventType.lowercase().replace('_', '-')
}
