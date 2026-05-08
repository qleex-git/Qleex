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
        // `docs/env.prod.example` instead of the real Cloudflare key.
        if (secret.startsWith("0x") && secret.length < 16) {
            throw IllegalStateException(
                "TURNSTILE_SECRET_KEY looks like a placeholder ('${secret}'). " +
                    "Real Cloudflare secret keys are 35+ chars starting with '0x'. " +
                    "Get the real value from Cloudflare → Turnstile → site → Settings.",
            )
        }

        log.info("TurnstileStartupValidator: enabled=true, secretKey present (length={}). OK.", secret.length)
    }
}
