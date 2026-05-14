package com.qleex.notifications.transport

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Shadow-send configuration (plan §13.8). When ops enables shadow-send for a
 * template, the rendered email is ADDITIONALLY mirrored to a sink mailbox so
 * operators can verify rendering across recipient cohorts before flipping a
 * new template to general availability. The real recipient still receives
 * the original send unchanged — shadow is observation, not replacement.
 *
 * Config shape (`application.yml`):
 * ```yaml
 * app:
 *   email:
 *     shadow:
 *       enabled: true                    # global on/off (default false — no shadow)
 *       sink-recipient: shadow@qleex.com # all mirrored sends route here
 *       templates:                       # per-template opt-in
 *         booking-no-show: true
 *         gift-card-activated: true
 * ```
 *
 * Per-template opt-in keeps the shadow load focused — enabling shadow for
 * `otp-login` (8 sends/sec at peak) would double SES throughput overnight.
 * The two-level gate (`enabled` global + `templates[name]` per-template)
 * means flipping `enabled=false` is a single-config kill-switch for ALL
 * shadow traffic without losing per-template config.
 *
 * v1 sends a 100% mirror per matched template. Fractional shadow (5%
 * sample) is deferred until ops needs it — the simpler shape is enough for
 * "verify rendering" usage (single send is sufficient sample for visual
 * QA; volume tuning is a different problem).
 *
 * Bean discovery: `@ConfigurationPropertiesScan` on `Application.kt`.
 */
@ConfigurationProperties(prefix = "app.email.shadow")
class EmailShadowSendProperties {
    private val log = LoggerFactory.getLogger(EmailShadowSendProperties::class.java)

    /**
     * Master switch. When false, no shadow sends fire regardless of
     * per-template config. Default false.
     */
    var enabled: Boolean = false

    /**
     * Email address that receives all mirrored sends. Operator-owned mailbox
     * (e.g. `shadow@qleex.com` forwarded to a Slack channel via a Yandex
     * Mail filter). When blank, shadow-send is effectively disabled
     * regardless of the master switch.
     */
    var sinkRecipient: String = ""

    /**
     * Per-template opt-in map. Templates absent from the map are NOT
     * shadow-sent even when the master switch is on — explicit opt-in
     * required so enabling globally doesn't silently mirror every send.
     */
    var templates: Map<String, Boolean> = emptyMap()

    /**
     * @return true ONLY when (a) master switch on, (b) sink recipient
     *   configured, (c) the template is explicitly opted-in.
     */
    fun shouldShadow(template: String?): Boolean {
        if (!enabled) return false
        if (sinkRecipient.isBlank()) return false
        if (template == null) return false
        return templates[template] == true
    }

    /**
     * PR-13 review-fix MED: surface misconfiguration at boot rather than at
     * first shadow send. When `enabled=true` but `sinkRecipient` is blank or
     * doesn't look like an address, every shadow send would fail at the
     * provider with `REJECTED_VALIDATION` and be silently swallowed by the
     * best-effort catch in `EmailDeliveryService.maybeShadowSend`. The WARN
     * log gives ops a single boot-time signal for the typo. We don't fail
     * boot — `shouldShadow` returns false on blank, so the misconfig is
     * benign at runtime; the warn just prevents silent drift.
     */
    @PostConstruct
    fun validate() {
        if (!enabled) return
        if (sinkRecipient.isBlank()) {
            log.warn(
                "app.email.shadow.enabled=true but sinkRecipient is blank — shadow-send is OFF. " +
                    "Set app.email.shadow.sink-recipient to an operator-owned mailbox.",
            )
            return
        }
        if (!sinkRecipient.contains('@')) {
            log.warn(
                "app.email.shadow.sink-recipient='{}' is missing '@' — shadow sends will be rejected " +
                    "by the provider. Verify the address.",
                sinkRecipient,
            )
        }
    }
}
