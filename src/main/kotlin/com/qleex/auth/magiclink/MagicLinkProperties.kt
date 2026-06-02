package com.qleex.auth.magiclink

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.auth.magic-link.*` — passwordless email magic-link sign-in.
 *
 * Default ON since 2026-06-02 (product decision) — set MAGIC_LINK_ENABLED=false to
 * kill-switch per-env. Magic-link is CLIENT/MASTER only (staff stay OTP-only);
 * email-OTP remains the always-available cross-device fallback.
 */
@Validated
@ConfigurationProperties(prefix = "app.auth.magic-link")
data class MagicLinkProperties(
    /** Master switch. False → request/verify endpoints return 404 (controller gate). */
    val enabled: Boolean = true,

    /** Link lifetime. 10 min — short enough to bound a leaked/forwarded link, long
     *  enough for a human to fetch it from a noisy inbox. */
    @field:Min(60)
    val ttlSeconds: Long = 600,

    /** Max link requests per identifier within [requestLimitWindowSeconds]. */
    @field:Min(1)
    val requestLimit: Long = 5,

    @field:Min(1)
    val requestLimitWindowSeconds: Long = 600,

    /** Min gap between successive link requests for one identifier. */
    @field:Min(1)
    val cooldownSeconds: Long = 60,
)
