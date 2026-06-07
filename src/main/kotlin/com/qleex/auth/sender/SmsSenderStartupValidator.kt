package com.qleex.auth.sender

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * W12.E #1: Fail-fast guard for prod / staging.
 *
 * In `local` / `test` / `e2e` we expect the [MockSmsSender] bean. In
 * `prod` / `staging` we expect either a real [SmsSender] (typically
 * [SmscRuSender], gated by `app.auth.senders.smsc-ru.enabled=true`).
 * If we boot a non-dev profile without an SmsSender, OTP login simply
 * stops working — silently for any user not on Telegram Gateway. That
 * outage is far worse than a refusal to start, so this validator throws
 * at startup with a clear, actionable message.
 *
 * Active only on profiles `prod` / `staging` AND when `app.auth.phone.enabled=true`.
 * When phone-auth is disabled the validator is absent — boot succeeds without an
 * `SmsSender` bean, which is the intended state until the legal entity / SMS
 * aggregator contract is in place. See `PhoneAuthFeatureFlag` + the
 * `phone-auth-toggle` runbook for the enable procedure.
 */
@Component
@Profile("prod", "staging")
@ConditionalOnProperty(value = ["app.auth.phone.enabled"], havingValue = "true")
class SmsSenderStartupValidator(
    private val smsSender: SmsSender?,
    private val senderProperties: SenderProperties,
) {
    private val log = LoggerFactory.getLogger(SmsSenderStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (smsSender == null) {
            throw IllegalStateException(
                "No SmsSender bean is registered for an active prod/staging profile. " +
                    "OTP login would silently fail. Configure a real provider — set " +
                    "`app.auth.senders.smsc-ru.enabled=true` (env: SMSC_RU_ENABLED=true) and " +
                    "supply SMSC_RU_LOGIN+SMSC_RU_PASSWORD (or SMSC_RU_APIKEY). To intentionally " +
                    "run without SMS in a non-prod environment, deactivate the `prod`/`staging` profile.",
            )
        }
        // Fail-fast on a misconfigured smsc.ru: enabled but no auth path. Without
        // this the bean boots, then EVERY OTP send fails at runtime with smsc.ru
        // error_code=1 (auth). login+password OR apikey must be present.
        if (senderProperties.smscRu.enabled) {
            val hasLogin = senderProperties.smscRu.login.isNotBlank()
            val hasApikey = senderProperties.smscRu.apikey.isNotBlank()
            if (!hasLogin && !hasApikey) {
                throw IllegalStateException(
                    "app.auth.senders.smsc-ru.enabled=true but no auth credentials are set. " +
                        "Provide SMSC_RU_LOGIN+SMSC_RU_PASSWORD or SMSC_RU_APIKEY.",
                )
            }
            if (hasLogin && senderProperties.smscRu.password.isBlank()) {
                throw IllegalStateException(
                    "SMSC_RU_LOGIN is set but SMSC_RU_PASSWORD is blank — login auth needs both.",
                )
            }
        }
        // F5 audit-2026-05-09: blank sender causes smsc.ru to use their generic default,
        // which carriers may replace or reject. Pre-registered Latin sender ID
        // is required for reliable delivery on Russian networks.
        if (senderProperties.smscRu.enabled && senderProperties.smscRu.sender.isBlank()) {
            log.warn(
                "SmsSenderStartupValidator: app.auth.senders.smsc-ru.sender is blank — " +
                    "smsc.ru will use a generic sender name. Set a pre-registered Latin sender " +
                    "ID (max 11 chars) in application-prod.yml to ensure message deliverability.",
            )
        }
        log.info("SmsSenderStartupValidator: SmsSender bean=${smsSender.javaClass.simpleName} OK")
    }
}
