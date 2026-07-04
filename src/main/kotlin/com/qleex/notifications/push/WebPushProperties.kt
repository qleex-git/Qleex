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
     * [enabled] gates native endpoint *registration*; each transport has its own
     * enabled flag that gates *delivery*. All credentials come from env/Lockbox.
     */
    data class NativeConfig(
        val enabled: Boolean = false,
        val apns: ApnsConfig = ApnsConfig(),
        val fcm: FcmConfig = FcmConfig(),
        val rustore: RuStoreConfig = RuStoreConfig(),
        val hms: HmsConfig = HmsConfig(),
    )

    /** Apple Push Notification service — token-based (.p8) ES256 JWT auth. */
    data class ApnsConfig(
        val enabled: Boolean = false,
        val teamId: String = "",
        val keyId: String = "",
        /** APNs topic — the app bundle id. */
        val bundleId: String = "",
        /** PKCS#8 EC private key (.p8 contents, PEM body). */
        val privateKey: String = "",
        /** true → api.sandbox.push.apple.com (dev/TestFlight); false → api.push.apple.com. */
        val useSandbox: Boolean = false,
    )

    /** Firebase Cloud Messaging HTTP v1 — OAuth2 service-account auth. Best-effort in RF. */
    data class FcmConfig(
        val enabled: Boolean = false,
        val projectId: String = "",
        val clientEmail: String = "",
        /** PKCS#8 RSA private key (service-account PEM body). */
        val privateKey: String = "",
    )

    /** RuStore Push (VK) — primary Android transport in RF; works without Google Play Services. */
    data class RuStoreConfig(
        val enabled: Boolean = false,
        val projectId: String = "",
        /** Service token used as the Bearer credential (or exchanged for one). */
        val serviceToken: String = "",
    )

    /** Huawei Push Kit (AppGallery) — OAuth2 client-credentials auth. */
    data class HmsConfig(
        val enabled: Boolean = false,
        val projectId: String = "",
        val appId: String = "",
        val appSecret: String = "",
    )
}
