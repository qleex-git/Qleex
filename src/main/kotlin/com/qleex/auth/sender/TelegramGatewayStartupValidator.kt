package com.qleex.auth.sender

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * Fail-fast guard against an audit-2026-05-09 finding (VB2): Telegram Gateway
 * sends webhooks to `callback_url` (delivery_status updates) signed with HMAC
 * via `X-Request-Timestamp` + `X-Request-Signature` headers. The receiving
 * controller MUST verify the signature; a permitAll endpoint that just trusts
 * the body lets an attacker forge `delivered` / `read` events for arbitrary
 * `request_id`s — masking real failures and confusing our SMS-fallback logic.
 *
 * That controller does not yet exist in this codebase. Until it does, having
 * `callback_url` non-empty would either:
 *   1. produce 404/connection-refused on Telegram's side (best case — wasted
 *      retries 10× per webhook delivery), or
 *   2. hit some unintended endpoint that didn't expect signed POSTs (worst
 *      case — silent acceptance of forged events).
 *
 * We use the polling path via `checkVerificationStatus` for SMS-fallback
 * timing; Telegram's documented 10× retry budget means losing a webhook is
 * not a functional gap. Operator should leave callback_url unset until the
 * controller lands. This validator throws on prod/staging if it isn't.
 *
 * Scope mirrors [com.qleex.security.TurnstileStartupValidator]:
 * `@Profile("prod","staging")` — local / e2e legitimately may set test URLs.
 */
@Component
@Profile("prod", "staging")
@ConditionalOnProperty("app.auth.senders.telegram-gateway.enabled", havingValue = "true")
class TelegramGatewayStartupValidator(
    private val props: SenderProperties,
) {
    private val log = LoggerFactory.getLogger(TelegramGatewayStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        val gw = props.telegramGateway
        if (gw.callbackUrl.isNotBlank()) {
            throw IllegalStateException(
                "app.auth.senders.telegram-gateway.callback-url is set ('${gw.callbackUrl}'), " +
                    "but no webhook controller with HMAC X-Request-Signature verification exists yet. " +
                    "Telegram Gateway would forge-trust ANY signed body delivered to the URL. " +
                    "Either: (a) leave the property blank — SMS-fallback timing already works via " +
                    "checkVerificationStatus polling; or (b) implement a controller per " +
                    "https://core.telegram.org/gateway/api (HMAC-SHA256 with secret_key=SHA256(token), " +
                    "data_check_string=timestamp + '\\n' + body) before re-enabling this property.",
            )
        }
        if (gw.token.isBlank()) {
            throw IllegalStateException(
                "app.auth.senders.telegram-gateway.enabled=true but token is blank. Get the token from " +
                    "https://gateway.telegram.org/account/api (NOT my.telegram.org — Gateway has its own cabinet).",
            )
        }
        log.info(
            "TelegramGatewayStartupValidator: enabled=true, ttlSeconds={}, fallbackMode={}, callbackUrl=blank-as-required. OK.",
            gw.ttlSeconds, gw.fallbackMode,
        )
    }
}
