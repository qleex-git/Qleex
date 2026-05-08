package com.qleex.notifications.transport.postbox

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Yandex Cloud Postbox transport configuration.
 *
 * `endpoint`, `region` carry sensible defaults so a fresh-clone Mac dev environment doesn't
 * need to set them; everything secret comes from environment variables (POSTBOX_ACCESS_KEY,
 * POSTBOX_SECRET_KEY, POSTBOX_WEBHOOK_HMAC_SECRET) which `PostboxStartupValidator` enforces in
 * non-test profiles.
 *
 * `defaultFromAddress` / `defaultFromName` / `replyToAddress` can be overridden per-deploy via
 * env so staging mailboxes don't claim to be `noreply@qleex.com`. The validation `@NotBlank`
 * is intentionally light — empty / placeholder values are caught by the startup validator
 * with a richer error message.
 */
@ConfigurationProperties(prefix = "app.email.postbox")
@Validated
data class PostboxProperties(
    val endpoint: String = "https://postbox.cloud.yandex.net",
    val region: String = "ru-central1",

    val accessKey: String = "",
    val secretKey: String = "",

    /** HMAC secret shared with the Cloud Function bridge that POSTs webhook events to us. */
    val webhookSecret: String = "",

    @field:NotBlank
    val defaultFromAddress: String = "noreply@qleex.com",

    @field:NotBlank
    val defaultFromName: String = "Qleex",

    @field:NotBlank
    val replyToAddress: String = "support@qleex.com",
)
