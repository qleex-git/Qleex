package com.qleex.notifications.push

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/**
 * Fail-fast guard for Web Push misconfiguration.
 *
 * When `app.push.web.enabled=true` the app MUST have a valid VAPID keypair.
 * Without one, [WebPushTransport] is still wired into the dispatch pipeline but
 * every send fails, and `/api/v1/app/push/vapid-key` 503s so no browser can
 * even subscribe — a silent, invisible-from-outside broken state. Rather than
 * let that reach runtime (where the orchestrator would retry each send forever),
 * refuse to boot.
 *
 * Gated on the flag via [ConditionalOnProperty] so local / test / e2e with web
 * push off never trip it — and so enabling web push in ANY profile is held to
 * the same key requirement. Mirrors
 * [com.qleex.security.TurnstileStartupValidator] /
 * `com.qleex.auth.sender.SmsSenderStartupValidator`.
 */
@Component
@ConditionalOnProperty("app.push.web.enabled", havingValue = "true")
class WebPushStartupValidator(
    private val vapidKeyService: VapidKeyService,
) {
    private val log = LoggerFactory.getLogger(WebPushStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (vapidKeyService.vapidKeys == null) {
            throw IllegalStateException(
                "PUSH_WEB_ENABLED=true but the VAPID keypair is missing or invalid. " +
                    "app.push.web.public-key / private-key must be the raw base64url form from " +
                    "deploy/scripts/gen-vapid.sh (87-char public, 43-char private). Every web-push " +
                    "send would fail and /api/v1/app/push/vapid-key would 503 so no browser could " +
                    "subscribe. Set VAPID_PUBLIC_KEY / VAPID_PRIVATE_KEY in Lockbox, or set " +
                    "PUSH_WEB_ENABLED=false.",
            )
        }
        log.info("WebPushStartupValidator: VAPID keypair valid — web push enabled. OK.")
    }
}
