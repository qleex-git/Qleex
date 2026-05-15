package com.qleex.notifications.email

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.transport.LifecycleEmailService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.validation.annotation.Validated
import java.time.Clock
import java.time.Duration
import java.util.Locale

/**
 * End-to-end synthetic canary for the outbound email pipeline. Every 15 min sends
 * a render+send through the real provider to a controlled mailbox. Failure to
 * send (Postbox auth, DNS, DKIM, render error) shows up as `email_canary_send_total
 * {result="failure"}` immediately. The companion delivery-event lag tracking lives
 * in PR-4.5 (webhook-side gauge); for now this PR pins the SEND-side signal.
 *
 * Counters emitted:
 *  - `email_canary_send_total{result=success|failure}` — bucket per scheduled fire.
 *  - `email_canary_render_error_total{template,reason}` — when the OTP render
 *    itself throws.
 *
 * Configuration (`app.email.canary.*`):
 *  - `enabled` (default false) — flip on per environment after Phase-0 deploy.
 *  - `recipient` — controlled mailbox the team owns, e.g. `canary@qleex.com`.
 *  - `cron`     — 15-min default; tighten to 5-min once volume justifies the cost.
 *
 * Defaults OFF to keep dev/test/local profiles silent. Operators flip on in prod
 * after `app.email.management.enabled=true` AND a sandbox identity is verified
 * + cross-client check passed (per `docs/runbooks/postbox.md`).
 */
@Component
@ConditionalOnProperty(prefix = "app.email.canary", name = ["enabled"], havingValue = "true")
class EmailCanaryScheduler(
    private val executor: ScheduledJobExecutor,
    private val lifecycleEmailService: LifecycleEmailService,
    private val canaryProperties: EmailCanaryProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(EmailCanaryScheduler::class.java)

    @Scheduled(cron = "\${app.email.canary.cron:0 */15 * * * *}")
    fun run() {
        executor.execute(
            JobConfig(
                name = "email-canary",
                // 2-min lease vs <1s typical Postbox sync send (AWS SES SDK socket
                // timeout is 30s) — 4× headroom prevents next-fire double-send if a
                // single call stalls. Realistic ceiling, not a hot path.
                lockLease = Duration.ofMinutes(2),
                jobCategory = JobCategory.NOTIFICATION,
                batchSize = 1,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            send()
        }
    }

    private fun send() {
        val recipient = canaryProperties.recipient
        if (recipient.isBlank()) {
            log.warn("email-canary: recipient is blank — skipping fire (set app.email.canary.recipient)")
            return
        }
        val nonce = clock.millis().toString().takeLast(6)
        try {
            // Reuse the EMAIL_ADD verify template — minimal model surface, OTP-style
            // shape so the render exercises the i18n + MJML + Thymeleaf path without
            // pulling in template-specific data dependencies.
            lifecycleEmailService.sendEmailAddVerify(
                to = recipient,
                locale = Locale.forLanguageTag("ru"),
                code = nonce,
            )
            // Same tag-set (result + errorClass) on success and failure so Prometheus
            // aggregations like `sum by (result) (rate(email_canary_send_total[5m]))`
            // pick up both buckets cleanly. Success uses the empty-sentinel
            // errorClass per Micrometer convention.
            meterRegistry.counter(
                "email.canary.send",
                "result", "success",
                "errorClass", "",
            ).increment()
            log.info("email-canary: sent to={} nonce={}", PiiMasker.maskEmail(recipient), nonce)
        } catch (e: Exception) {
            meterRegistry.counter(
                "email.canary.send",
                "result", "failure",
                "errorClass", e.javaClass.simpleName,
            ).increment()
            log.warn(
                "email-canary: send FAILED to={} nonce={}: {}",
                PiiMasker.maskEmail(recipient), nonce, e.message,
            )
        }
    }
}

/**
 * `app.email.canary.*` — synthetic-email canary configuration.
 *
 * Defaults are safe (disabled, no recipient). Operator must set both
 * `enabled=true` AND `recipient=…` in environment-overlay yaml before the
 * scheduler fires.
 *
 * Note: there is no `cron` field here. The `@Scheduled` annotation on
 * `EmailCanaryScheduler.run` reads `app.email.canary.cron` directly via SpEL
 * (resolved once at startup); a Kotlin field on this data class would be
 * silently ignored. To change the cadence, set the env var and restart —
 * dynamic-cron rewiring would need a `SchedulingConfigurer`, deferred until
 * the cadence actually changes per-environment.
 */
@Validated
@ConfigurationProperties(prefix = "app.email.canary")
data class EmailCanaryProperties(
    val enabled: Boolean = false,
    /** Controlled mailbox the engineering team owns. e.g. `canary@qleex.com`. */
    val recipient: String = "",
)
