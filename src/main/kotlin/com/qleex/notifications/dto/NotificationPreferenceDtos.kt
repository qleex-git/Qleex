package com.qleex.notifications.dto

data class ChannelPreferenceDto(
    val enabled: Boolean,
    val available: Boolean,
    val editable: Boolean,
    val contactMasked: String?,
)

data class NotificationPreferencesDto(
    val telegram: ChannelPreferenceDto,
    val email: ChannelPreferenceDto,
    val sms: ChannelPreferenceDto,
)

data class UpdateNotificationPreferencesDto(
    val email: Boolean? = null,
    val sms: Boolean? = null,
)
