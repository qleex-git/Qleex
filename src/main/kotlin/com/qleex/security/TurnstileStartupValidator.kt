package com.qleex.security

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * Fail-fast guard for Turnstile misconfiguration on prod / staging.
 *
 * Two known bad states the platform must NEVER boot in:
 *   1. `enabled=true` with a blank `secret-key` — every auth request
 *      returns 409 "Проверка CAPTCHA не пройдена" because [TurnstileService]
 *      cannot complete the siteverify call. Effectively all OTP login
 *      is broken and the cause is invisible from the outside.
 *   2. `enabled=true` with the literal placeholder string from
 *      `env.prod.example` (operator forgot to fill in Lockbox).
 *
 * Active only on `prod` / `staging` profiles — local / test / e2e
 * legitimately run with `enabled=false` and no secret. Mirrors the
 * pattern of [com.qleex.auth.sender.SmsSenderStartupValidator].
 */
@Component
@Profile("prod", "staging")
class TurnstileStartupValidator(
    private val properties: TurnstileProperties,
) {
    private val log = LoggerFactory.getLogger(TurnstileStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (!properties.enabled) {
            log.warn(
                "Turnstile is DISABLED on a non-dev profile. " +
                    "OTP endpoints accept any traffic without bot verification. " +
                    "Set TURNSTILE_ENABLED=true + TURNSTILE_SECRET_KEY in Lockbox before opening the prod gate.",
            )
            return
        }

        val secret = properties.secretKey.trim()
        if (secret.isEmpty()) {
            throw IllegalStateException(
                "TURNSTILE_ENABLED=true but TURNSTILE_SECRET_KEY is blank. " +
                    "Every OTP request would 409 with 'Проверка CAPTCHA не пройдена' " +
                    "and the cause would be invisible from the outside. Either set " +
                    "the secret key in Lockbox 'qleex-prod-app-env' (key TURNSTILE_SECRET_KEY) " +
                    "and re-run fetch-secrets.sh, or set TURNSTILE_ENABLED=false to bypass.",
            )
        }

        // Common operator footgun: pasted the placeholder from
        // `docs/env.prod.example` instead of the real Cloudflare key. Real
        // keys match `^0x[0-9a-zA-Z_-]{30,}$` (35+ chars, base62-ish + dashes).
        // Audit-2026-05-09 follow-up: previously used a length-only heuristic
        // that passed long placeholder strings ("0xPLACEHOLDER_FILL_ME_IN").
        if (!PROD_SECRET_KEY_REGEX.matches(secret)) {
            throw IllegalStateException(
                "TURNSTILE_SECRET_KEY does not match real Cloudflare secret-key shape " +
                    "(expected /^0x[0-9a-zA-Z_-]{30,}\$/). Got length=${secret.length}, " +
                    "starts-with=${secret.take(2)}***. Get the real value from Cloudflare → " +
                    "Turnstile → site → Settings.",
            )
        }

        if (properties.expectedHostnames.isEmpty()) {
            log.warn(
                "TurnstileStartupValidator: expectedHostnames is empty — hostname-binding " +
                    "validation (Cloudflare-recommended VB3 audit) is DISABLED. Phishing " +
                    "relays of this site key will pass. Set " +
                    "app.security.turnstile.expected-hostnames in application-prod.yml.",
            )
        }
        // Phase A3 — don't log secret length; presence boolean is enough
        // for diagnostic and removes the brute-force fingerprint hint.
        log.info("TurnstileStartupValidator: enabled=true, secretKey=[REDACTED], expectedHostnames={}. OK.", properties.expectedHostnames)
    }

    companion object {
        private val PROD_SECRET_KEY_REGEX = Regex("^0x[0-9a-zA-Z_-]{30,}$")
    }
}
