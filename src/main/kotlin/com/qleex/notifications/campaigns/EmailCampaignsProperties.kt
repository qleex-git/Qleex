package com.qleex.notifications.campaigns

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * PR-§11.5 — Email Campaigns master configuration.
 *
 * Bound from `app.email.campaigns.*` via @ConfigurationPropertiesScan on
 * Application.kt. Default-OFF: the entire admin surface returns 404 when
 * [enabled] is false. Ship-dark posture matches PHONE_AUTH_ENABLED — flag
 * stays OFF in production until staging dry-run + bounce/complaint alerts
 * are wired + first canary send proves end-to-end.
 *
 * All tunables are configurable per environment without redeploy:
 *  - [sendRatePerSecond] — conservative 10/s default until Yandex Postbox
 *    quota for the prod account is confirmed (vendor data not in source
 *    today; H2 of the design review). Worker rate-limiter reads this at
 *    schedule time.
 *  - [bouncePauseThresholdPercent] / [complaintPauseThresholdPercent] —
 *    auto-PAUSE thresholds, mandatory for RU mailbox-provider reputation
 *    (Yandex stricter than Gmail). Tighten before flag-on if needed.
 *  - [audienceCap] — hard upper bound on per-campaign audience size at
 *    BOTH /preview (422 warning) AND /schedule (422 refusal). Protects
 *    against blast-radius blow-up from a misconfigured filter.
 *  - [maxAttempts] — per-recipient retry ceiling before status='FAILED'.
 *    Existing NotificationDeliveryRetryProcessor backstops are NOT used
 *    by campaign sends (campaign worker has its own retry loop).
 */
@ConfigurationProperties(prefix = "app.email.campaigns")
@Validated
data class EmailCampaignsProperties(
    /** Master flag — when false, every campaign endpoint returns 404. */
    val enabled: Boolean = false,

    /** Hard cap on per-campaign audience size. Hit at /preview (warn) + /schedule (refuse). */
    @field:Positive
    val audienceCap: Int = 10_000,

    /** Outbound send rate — feeds Guava RateLimiter in the batch processor. */
    @field:Positive
    val sendRatePerSecond: Int = 10,

    /** Auto-PAUSE if bounce_count / delivered_count > this percent over the rolling window. 0.0 = trip on any bounce. */
    @field:PositiveOrZero
    val bouncePauseThresholdPercent: Double = 2.0,

    /** Auto-PAUSE if complaint_count / delivered_count > this percent. Yandex SLA: 0.3 %. 0.0 = trip on any complaint. */
    @field:PositiveOrZero
    val complaintPauseThresholdPercent: Double = 0.1,

    /** Don't auto-PAUSE before at least this many successful sends — otherwise 1 bounce out of 10 trips at 10 %. */
    @field:Min(1)
    val pauseThresholdMinSends: Int = 100,

    /** Rolling window over which bounce/complaint rates are evaluated. */
    @field:Min(1)
    val pauseThresholdWindowMinutes: Int = 5,

    /** Per-recipient retry ceiling before marking FAILED. */
    @field:Min(1)
    val maxAttempts: Int = 3,
)
