package com.qleex.notifications.synthetic

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.notifications.content.EmailPreviewFixtures
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration
import java.util.Locale
import java.util.UUID

/**
 * ADR 0012 §Phase 6.3 — daily broad-coverage synthetic-template probe.
 *
 * Once a day (cron `0 0 4 * * *` UTC = 07:00 МСК, off-hours), this scheduler
 * renders + sends EVERY top-level email template in both RU and EN locales
 * to a dedicated engineering-controlled mailbox. Each probe exercises the
 * full pipeline: i18n bundle lookup, Thymeleaf substitution, react-email
 * render (ADR 0012 — MJML retired, react-email is the only engine), juice/CSS
 * inlining, 80 KB size cap, 8-header compliance assertion, Postbox API
 * submission, DKIM signing, recipient-MX delivery.
 *
 * Companion to [com.qleex.notifications.email.EmailCanaryScheduler]:
 *  - Canary: 1 template × every 15 min  → fast detection of pipeline-level
 *    breakage (Postbox auth, DKIM, render).
 *  - Synthetic (this one): 34 templates × 2 locales × once daily → broad
 *    detection of per-template render regressions and per-template-class
 *    delivery quirks (size cap, link-rewriting, fiscal headers, plural
 *    rendering).
 *
 * Three monitored signals:
 *   1. **Render failure** (synchronous) — wrap `renderer.render(...)` in
 *      try/catch. `email.synthetic.render.fail{template,locale,reason}` fires
 *      immediately at probe time.
 *   2. **Send failure** (synchronous) — wrap `deliveryService.send(...)` in
 *      try/catch. `email.synthetic.send.fail{template,locale,reason}` fires
 *      at provider-rejection time (4xx/5xx from Postbox).
 *   3. **Bounce / complaint** (asynchronous) — recorded by
 *      [com.qleex.notifications.transport.postbox.PostboxWebhookEventDispatcher]
 *      when a webhook event whose recipient matches
 *      [EmailSyntheticProperties.recipient] arrives. Bucketed to
 *      `email.synthetic.bounce` / `email.synthetic.complaint` counters,
 *      tagged by template (read from the [com.qleex.notifications.entity.NotificationDelivery]
 *      row by `providerMessageId` lookup, which carries `eventType` = template).
 *
 * Defaults OFF on every profile. Operators flip `app.email.synthetic.enabled=true`
 * in prod overlay after `app.email.management.enabled=true` AND a sandbox
 * identity is verified per `docs/runbooks/postbox.md`. The boot validator
 * ([EmailSyntheticStartupValidator]) blocks startup with `enabled=true` +
 * blank or shared-with-canary recipient.
 *
 * Quota math: 34 templates × 2 locales = 68 sends/day. Pacing via a 750ms
 * sleep between sends keeps the burst at ~1.3/s (well under Postbox default
 * 14 mail/sec free-tier; total wall time ~60s). Pacing is also a
 * defence-in-depth against single-fire quota exhaustion on a constrained
 * sandbox account.
 */
@Component
@ConditionalOnProperty(prefix = "app.email.synthetic", name = ["enabled"], havingValue = "true")
class EmailSyntheticTemplateMonitor(
    private val executor: ScheduledJobExecutor,
    private val renderer: EmailTemplateRenderer,
    private val deliveryService: EmailDeliveryService,
    private val postboxProperties: PostboxProperties,
    private val syntheticProperties: EmailSyntheticProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(EmailSyntheticTemplateMonitor::class.java)

    /**
     * Daily scheduler entry-point. The probe loop blocks for ~70s wall-time
     * (paceMs × 68 probes + per-probe render+send). This is safe under TWO
     * defence layers:
     *  1. `spring.threads.virtual.enabled=true` (application.yml) routes
     *     @Scheduled tasks to virtual threads — `Thread.sleep` does NOT pin
     *     a platform thread, so other schedulers fire concurrently.
     *  2. `spring.task.scheduling.pool.size: 5` (application.yml) provides
     *     a platform-thread fallback: even if virtual threads are disabled
     *     (test override, future regression), a pool of 5 still lets other
     *     @Scheduled jobs fire concurrently with this one.
     * Removing EITHER property requires re-reading the 70s monopolization
     * trade-off — see ADR 0012 §Phase 6.3 review-fix HIGH-1.
     */
    @Scheduled(cron = "\${app.email.synthetic.cron:0 0 4 * * *}")
    fun run() {
        executor.execute(
            JobConfig(
                name = "email-synthetic-template-probe",
                // 68 sends × ~1s each (with 750ms inter-send pace + ~250ms render
                // + Postbox synchronous SDK call) ≈ 70-90s expected wall time.
                // 10-min lock-lease gives ~7× headroom for slow days (DKIM
                // re-sign cache miss, Postbox transient 5xx with retry).
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.NOTIFICATION,
                // batchSize is informational here; the loop counts sends manually.
                batchSize = EmailPreviewFixtures.ALL_TEMPLATES.size * LOCALES.size,
                // FAIL_FAST is the accurate semantic at THIS layer — the
                // outer try/catch in ScheduledJobExecutor.runJob catches
                // Throwable from `work()`, so genuinely-unrecoverable
                // conditions (OutOfMemoryError, InterruptedException) DO
                // abort the run.
                //
                // The per-probe iteration-continue behaviour lives in
                // `probeSingle`'s try/catch (Exception only, not Throwable),
                // which absorbs render + send failures BEFORE they bubble to
                // the executor. By the time `failureMode` is consulted, the
                // run has either completed all probes or crashed on something
                // unrecoverable — there's nothing for CONTINUE_PER_ITEM to do.
                // Review-fix M1 (2026-05-18): CONTINUE_PER_ITEM was decorative
                // (ScheduledJobExecutor doesn't read the field for iteration
                // continue semantics — see its kdoc "declarative metadata —
                // not enforced by ScheduledJobExecutor"). FAIL_FAST is the
                // honest label.
                failureMode = FailureMode.FAIL_FAST,
                maxRunDuration = Duration.ofMinutes(8),
            ),
        ) {
            probeAllTemplates()
        }
    }

    private fun probeAllTemplates() {
        val recipient = syntheticProperties.recipient.trim()
        // EmailSyntheticStartupValidator blocks boot when recipient is blank
        // AND enabled=true. This branch is the defence-in-depth — if the
        // validator is somehow skipped (test boot context, future refactor),
        // we still no-op rather than send to an empty string.
        if (recipient.isEmpty()) {
            log.warn("email-synthetic-template-probe: recipient blank, skipping (configure app.email.synthetic.recipient)")
            return
        }

        var successCount = 0
        var renderFailCount = 0
        var sendFailCount = 0

        for (template in EmailPreviewFixtures.ALL_TEMPLATES) {
            for (localeTag in LOCALES) {
                val locale = Locale.forLanguageTag(localeTag)
                when (probeSingle(template, locale, recipient)) {
                    ProbeOutcome.OK -> successCount++
                    ProbeOutcome.RENDER_FAIL -> renderFailCount++
                    ProbeOutcome.SEND_FAIL -> sendFailCount++
                }
                // Pace ~1.3/s to spread Postbox quota burn (see class KDoc).
                // 750ms × 68 = 51s minimum wall time, well within lock lease.
                // Configurable via app.email.synthetic.pace-ms; tests pass 0.
                if (syntheticProperties.paceMs > 0) {
                    Thread.sleep(syntheticProperties.paceMs)
                }
            }
        }

        meterRegistry.counter("email.synthetic.run.completed").increment()
        log.info(
            "email-synthetic-template-probe: completed. " +
                "ok={} renderFail={} sendFail={} of {} probes (recipient={})",
            successCount, renderFailCount, sendFailCount,
            EmailPreviewFixtures.ALL_TEMPLATES.size * LOCALES.size,
            recipient,
        )
    }

    private fun probeSingle(template: String, locale: Locale, recipient: String): ProbeOutcome {
        val deliveryId = UUID.randomUUID()
        val tags = arrayOf("template", template, "locale", locale.toLanguageTag())

        val rendered = try {
            renderer.render(
                EmailTemplateRenderer.RenderInput(
                    template = template,
                    locale = locale,
                    deliveryId = deliveryId,
                    // Synthetic probes don't have a real unsubscribe context;
                    // a placeholder URL keeps the renderer's header-completeness
                    // assertion happy. The link is never clicked (we send to
                    // an engineering mailbox); if it were, the redirect would
                    // 404 on the same allow-list as any other footer link.
                    unsubscribeUrl = "https://qleex.com/notifications/preferences?probe=synthetic",
                    model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT"),
                    // Scheduler-driven send with no user action → RFC 3834 AUTO_GENERATED
                    // (vs AUTO_REPLIED which is the dominant default for booking /
                    // OTP / receipts). Mismatched here would log spurious "spam-like"
                    // warnings in some mail-client telemetry.
                    autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
                ),
            )
        } catch (e: Exception) {
            // Cardinality bound: 34 templates × 2 locales × ~5 exception classes ≈ 340.
            // Acceptable for Prometheus.
            meterRegistry.counter(
                "email.synthetic.render.fail",
                "template", template,
                "locale", locale.toLanguageTag(),
                "reason", e.javaClass.simpleName,
            ).increment()
            log.warn(
                "email-synthetic-template-probe: RENDER FAIL template={} locale={}: {}",
                template, locale.toLanguageTag(), e.message,
            )
            return ProbeOutcome.RENDER_FAIL
        }

        val outgoing = OutgoingEmail(
            deliveryId = deliveryId,
            to = recipient,
            from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
            replyTo = postboxProperties.replyToAddress,
            subject = rendered.subject,
            htmlBody = rendered.htmlBody,
            plainBody = rendered.plainBody,
            headers = rendered.headers,
            tags = mapOf(
                "template" to template,
                "locale" to locale.toLanguageTag(),
                // Informational tag — surfaces on the OutgoingEmail.tags map so
                // downstream provider logs distinguish synthetic probes from
                // real-user sends. The suppression-skip guard is keyed on
                // RECIPIENT MATCH in `PostboxWebhookEventDispatcher.isSyntheticRecipient`,
                // NOT on this tag (the tag isn't persisted to the
                // NotificationDelivery row, so webhook-side lookup couldn't
                // read it even if we tried). See review-fix CRITICAL-1 for why
                // tag-keyed suppression skip would be a footgun.
                "synthetic" to "true",
            ),
            // Open/click tracking on synthetic sends is misleading — the engineering
            // team reading the inbox would register as engaged opens, polluting
            // user-engagement dashboards. Always UNTRACKED.
            configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
        )

        return try {
            deliveryService.send(outgoing, eventType = "SYNTHETIC_PROBE_${template.uppercase().replace('-', '_')}")
            meterRegistry.counter("email.synthetic.sent", *tags).increment()
            ProbeOutcome.OK
        } catch (e: Exception) {
            meterRegistry.counter(
                "email.synthetic.send.fail",
                "template", template,
                "locale", locale.toLanguageTag(),
                "reason", e.javaClass.simpleName,
            ).increment()
            log.warn(
                "email-synthetic-template-probe: SEND FAIL template={} locale={}: {}",
                template, locale.toLanguageTag(), e.message,
            )
            ProbeOutcome.SEND_FAIL
        }
    }

    private enum class ProbeOutcome { OK, RENDER_FAIL, SEND_FAIL }

    companion object {
        // Frozen set of locales the synthetic probe exercises. Matches the
        // i18n bundle coverage (email.properties = EN default + email_ru.properties).
        // Adding a third locale here requires landing the bundle file first or
        // Thymeleaf throws NoSuchMessageException on every probe.
        private val LOCALES: List<String> = listOf("ru", "en")
    }
}
