package com.qleex.auth.identity

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.identity.management.enabled` and friends — top-level toggle for the
 * Stage-4 connected-accounts surface (every `/me/identities/...` route).
 *
 * Defaults OFF — `IdentityManagementController` registers via
 * `@ConditionalOnProperty` so every route returns 404 until the flag flips.
 *
 * **Independent of**:
 *  - `app.auth.oauth.google.enabled` / `app.auth.oauth.apple.enabled` (those
 *    gate the LOGIN flow). Identity-management `connect` paths additionally
 *    check the corresponding `oauth.<provider>.enabled` because a disabled
 *    provider can't issue id_tokens we'd trust.
 *  - `app.auth.phone.enabled` (login-OTP flag). Identity-management has its
 *    own kill-switch.
 */
@Validated
@ConfigurationProperties(prefix = "app.identity.management")
data class IdentityManagementProperties(
    /** Master switch. False → controller absent → 404 on every route. */
    val enabled: Boolean = false,

    /**
     * Telegram link-token TTL. 10 minutes is enough for the user to open
     * Telegram and tap Start; longer windows accumulate stale rows and
     * widen the intercepted-deeplink window.
     */
    @field:Min(60)
    val telegramLinkTtlSeconds: Long = 600,

    /**
     * OAuth connect nonce TTL. 5 minutes covers the user opening the Google/
     * Apple picker + completing the prompt; replay defence against captured
     * login id_tokens bounds the attack window to this TTL.
     */
    @field:Min(60)
    val connectNonceTtlSeconds: Long = 300,

    /**
     * Disconnect burst-detector threshold. 3 disconnects within the window
     * fires a `SUSPICIOUS_IDENTITY_DISCONNECT_BURST` audit + counter.
     * Non-blocking — ops-only signal for account-takeover patterns.
     */
    @field:Min(2)
    val disconnectBurstThreshold: Int = 3,

    @field:Min(1)
    val disconnectBurstWindowMinutes: Long = 10,
)
