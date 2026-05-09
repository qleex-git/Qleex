package com.qleex.security

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Cloudflare Turnstile configuration.
 *
 * Bot-challenge gate on auth endpoints (`/api/v1/auth/{phone,email}/request`,
 * staff login, etc — see [com.qleex.auth.AuthController]). Verified
 * server-side by [TurnstileService] against Cloudflare's siteverify API.
 *
 * The site key (public) is bundled into the frontend at build time
 * via `NEXT_PUBLIC_TURNSTILE_SITE_KEY` in `qleex-web` — it is NOT
 * configured here. Only the secret key (server-side) lives in this
 * config + Lockbox.
 *
 * Defaults are deliberately conservative: `enabled=false`. A misconfigured
 * deploy (env var missing, secret blank) must NOT silently reject every
 * OTP — that would break login. [TurnstileStartupValidator] catches the
 * inverse mistake (enabled=true with blank secret) and fail-fasts on
 * prod/staging boot.
 */
@Validated
@ConfigurationProperties(prefix = "app.security.turnstile")
data class TurnstileProperties(
    val enabled: Boolean = false,
    val secretKey: String = "",
    val verifyUrl: String = "https://challenges.cloudflare.com/turnstile/v0/siteverify",
    /**
     * Cloudflare-doc-mandated server-side check: validate that the
     * `hostname` in the siteverify response matches a domain we control.
     * Without this gate, an attacker can copy our public site key, embed
     * the Turnstile widget on a phishing page, and replay the resulting
     * tokens against our backend — siteverify returns success=true but the
     * `hostname` field exposes the relay. Empty list = no enforcement
     * (intentional: dev / e2e profiles run with `enabled=false` anyway,
     * and staging may use a sub-domain we don't want hard-coded). Configure
     * `app.security.turnstile.expected-hostnames` in `application-prod.yml`.
     * Audit-2026-05-09 finding VB3.
     */
    val expectedHostnames: List<String> = emptyList(),
)
