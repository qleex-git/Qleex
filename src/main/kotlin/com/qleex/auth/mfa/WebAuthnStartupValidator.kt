package com.qleex.auth.mfa

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * Fail-fast guard for staff WebAuthn config on prod / staging.
 *
 * The browser enforces that `rpId` is a registrable suffix of the page origin. A prod boot with the
 * dev default `rpId=localhost` makes EVERY passkey ceremony fail silently — staff just fall back to
 * email-OTP and operators may never notice the feature shipped dead. So we refuse to start unless
 * the relying party is configured for the real staff domains.
 *
 * Active only on `prod` / `staging`. In `local` / `test` / `e2e` the localhost defaults are correct.
 */
@Component
@Profile("prod", "staging")
class WebAuthnStartupValidator(
    private val props: WebAuthnProperties,
) {
    private val log = LoggerFactory.getLogger(WebAuthnStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (props.rpId.equals("localhost", ignoreCase = true) || props.rpId.isBlank()) {
            throw IllegalStateException(
                "app.auth.staff.webauthn.rp-id is '${props.rpId}' on an active prod/staging profile. " +
                    "Staff passkeys would silently fail (rpId must be a registrable suffix of the " +
                    "admin/support origin). Set WEBAUTHN_RP_ID to the registrable apex (e.g. qleex.com) " +
                    "and WEBAUTHN_ORIGINS to the https staff hosts. rpId is IMMUTABLE once passkeys exist.",
            )
        }
        val badOrigins = props.origins.filter { !it.startsWith("https://") }
        if (badOrigins.isNotEmpty()) {
            throw IllegalStateException(
                "app.auth.staff.webauthn.origins contains non-https entries on prod/staging: $badOrigins. " +
                    "WebAuthn assertions require secure origins. Set WEBAUTHN_ORIGINS to https URLs.",
            )
        }
        log.info("WebAuthn RP validated: rpId={}, origins={}", props.rpId, props.origins)
    }
}
