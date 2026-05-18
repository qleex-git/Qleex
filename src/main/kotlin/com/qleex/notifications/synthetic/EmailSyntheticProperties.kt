package com.qleex.notifications.synthetic

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * `app.email.synthetic.*` — daily broad-coverage template-probe configuration.
 *
 * Companion to (not replacement for) [com.qleex.notifications.email.EmailCanaryProperties]:
 *  - Canary fires every 15 min with ONE template (email-add-verify) → catches
 *    pipeline-level breakage fast (Postbox auth, DNS, DKIM, render).
 *  - Synthetic-template fires once daily with ALL 34 templates × 2 locales →
 *    catches per-template render regressions and per-template-class delivery
 *    quirks (e.g. a template that exceeds the 80 KB Gmail size cap would
 *    bounce only here, not on the canary's single OTP template).
 *
 * Both share the same defence-in-depth recipient-match pattern in
 * `PostboxWebhookEventDispatcher`: a bounce/complaint event whose recipient
 * is `recipient` below can only be a synthetic-template probe (the address
 * is engineering-controlled, no real user can register the same mailbox).
 *
 * Defaults are safe (disabled, no recipient). Operator must set both
 * `enabled=true` AND `recipient=…` in the environment-overlay yaml before
 * the scheduler fires. A boot-time validator (`EmailSyntheticBootValidator`)
 * fails fast on misconfiguration rather than silently no-op'ing at fire time.
 *
 * Cron handling: same constraint as the canary — `@Scheduled(cron = …)` reads
 * SpEL once at startup, so the cron expression lives directly on the
 * annotation, not on this data class. The `cron` property below is exposed
 * for documentation + future SchedulingConfigurer migration if we ever need
 * dynamic-cron rewiring; today the annotation is the load-bearing source.
 */
@Validated
@ConfigurationProperties(prefix = "app.email.synthetic")
data class EmailSyntheticProperties(
    val enabled: Boolean = false,
    /**
     * Controlled mailbox the engineering team owns AND no real user can
     * register. Standard pattern: `synthetic@qleex.com` (qleex.com MX is
     * engineering-managed; user signups under qleex.com are forbidden by
     * the suppression policy). Distinct from the canary recipient so the
     * webhook dispatcher can bucket the two corpora separately.
     */
    val recipient: String = "",
    /**
     * Documented for human reference; the SpEL-resolved value on
     * [EmailSyntheticTemplateMonitor.run]'s @Scheduled annotation is what
     * actually drives firing. Default = 04:00 UTC daily (07:00 МСК — off-
     * hours so any quota burn doesn't compete with real user traffic).
     */
    val cron: String = "0 0 4 * * *",
    /**
     * Pace between probes inside one daily run, in milliseconds. Default 750ms
     * gives ~1.3/s sustained burst (well under Postbox default 14 mail/s) and
     * ~51s minimum wall time for the 68-probe corpus (well within the 10-min
     * scheduler lock lease). Tests override to 0 to keep the test wall-time
     * sub-second; runtime never needs to override.
     */
    val paceMs: Long = 750,
)
