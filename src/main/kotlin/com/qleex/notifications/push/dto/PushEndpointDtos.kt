package com.qleex.notifications.push.dto

import jakarta.validation.constraints.NotBlank
import java.time.Instant
import java.util.UUID

data class RegisterPushEndpointDto(
    @field:NotBlank
    val endpoint: String,
    val keys: PushKeysDto? = null,
    val deviceLabel: String? = null,
)

data class PushKeysDto(
    @field:NotBlank
    val p256dh: String,
    @field:NotBlank
    val auth: String,
)

data class UnregisterPushEndpointDto(
    @field:NotBlank
    val endpoint: String,
)

data class PushEndpointInfoDto(
    val id: UUID,
    val platform: String,
    val deviceLabel: String?,
    val userAgent: String?,
    val status: String,
    val createdAt: Instant,
    val isCurrentBrowser: Boolean,
)

data class VapidPublicKeyDto(val publicKey: String)
