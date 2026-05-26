package com.qleex.notifications.dto

import com.qleex.retention.enums.SuppressionCategory

data class ChannelPreferenceDto(
    val enabled: Boolean,
    val available: Boolean,
    val editable: Boolean,
    val contactMasked: String?,
)

/**
 * Stage 5 — extended to surface quiet-hours + the canonical
 * `categories: Map<SuppressionCategory, Boolean>` (true = enabled / not
 * opted-out). The legacy `rebookReminders` scalar is kept for FE
 * backwards compatibility and reflects `categories[REBOOK_REMINDERS]`.
 */
data class NotificationPreferencesDto(
    val telegram: ChannelPreferenceDto,
    val email: ChannelPreferenceDto,
    val sms: ChannelPreferenceDto,
    val push: ChannelPreferenceDto,
    val rebookReminders: Boolean = true, // legacy — mirrored from categories
    val quietHours: QuietHoursDto? = null,
    val categories: Map<SuppressionCategory, Boolean> = emptyMap(),
)

/**
 * Quiet-hours window — atomic triple. `null` on the parent DTO means no
 * window set. `HH:mm` 24-hour times; tz is an IANA zone id
 * (e.g. "Europe/Moscow").
 */
data class QuietHoursDto(
    val start: String,
    val end: String,
    val timezone: String,
)

data class UpdateNotificationPreferencesDto(
    val email: Boolean? = null,
    val sms: Boolean? = null,
    val push: Boolean? = null,
    val rebookReminders: Boolean? = null, // legacy
    val quietHours: QuietHoursDto? = null,
    val clearQuietHours: Boolean? = null, // explicit unset signal
    val categories: Map<SuppressionCategory, Boolean>? = null, // partial update
)
