package com.qleex.notifications.push

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.push")
data class WebPushProperties(
    val enabled: Boolean = false,
    val web: WebConfig = WebConfig(),
    val native: NativeConfig = NativeConfig(),
    @field:Positive val maxEndpointsPerUser: Int = 10,
    @field:Positive val ttlSeconds: Int = 86400,
    @field:Positive val staleDays: Int = 90,
    @field:Positive val maxFailureCount: Int = 5,
) {
    data class WebConfig(
        val enabled: Boolean = false,
        val publicKey: String = "",
        val privateKey: String = "",
        val subject: String = "mailto:push@qleex.com",
    )

    /**
     * Native mobile push (iOS APNs / Android FCM·RuStore·HMS). Separate from [web]
     * so the browser Web Push channel and the native channel roll out independently.
     * Per-transport credentials (APNs .p8, FCM service account, RuStore/HMS tokens)
     * are added here when the transports land (kept in Lockbox, not in this file).
     */
    data class NativeConfig(
        val enabled: Boolean = false,
    )
}
