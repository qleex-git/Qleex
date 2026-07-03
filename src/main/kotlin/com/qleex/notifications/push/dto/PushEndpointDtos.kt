package com.qleex.notifications.push.dto

import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class RegisterPushEndpointDto(
    // 4096 bounds the largest legitimate value: FCM registration tokens (~4 KB); APNs tokens and
    // Web Push subscription URLs are far shorter. Blocks unbounded-string storage abuse.
    @field:NotBlank
    @field:Size(max = 4096)
    val endpoint: String,
    val keys: PushKeysDto? = null,
    @field:Size(max = 256)
    val deviceLabel: String? = null,
    /**
     * Absent or WEB → browser Web Push (endpoint is an HTTPS URL, [keys] required).
     * IOS / ANDROID → native registration ([endpoint] is an opaque device token, no keys).
     */
    val platform: PushPlatform? = null,
    /**
     * Push transport. Required for ANDROID (one of FCM / RUSTORE / HMS); inferred for
     * WEB (WEB_PUSH) and IOS (APNS) when omitted.
     */
    val provider: PushProvider? = null,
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
    /** Absent → WEB (Web Push). IOS / ANDROID to revoke a native device token. */
    val platform: PushPlatform? = null,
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
