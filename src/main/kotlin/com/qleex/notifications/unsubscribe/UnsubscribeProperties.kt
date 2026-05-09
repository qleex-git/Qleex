package com.qleex.notifications.unsubscribe

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.unsubscribe.*` — RFC 8058 one-click unsubscribe token signing config.
 *
 * `secret` is the HMAC-SHA256 key used to sign + verify token payloads. Must be ≥ 32 bytes
 * base64 in non-test profiles; `PostboxStartupValidator`-style validator enforces presence.
 *
 * `tokenTtlDays` defaults to 30 — long enough that a user clicking an unsubscribe link from
 * a 2-week-old promo email still works, short enough that a leaked token has finite blast
 * radius. Marketing emails carry tokens with the same TTL; transactional emails use the
 * `manage notifications` link backed by the same token.
 */
@ConfigurationProperties(prefix = "app.unsubscribe")
@Validated
data class UnsubscribeProperties(
    val secret: String = "",
    val tokenTtlDays: Long = 30,
)
