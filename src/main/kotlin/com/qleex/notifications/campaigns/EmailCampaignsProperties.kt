package com.qleex.notifications.campaigns

import jakarta.validation.constraints.AssertTrue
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

    /**
     * Sliding-window for the "recent-rate" auto-pause check, in minutes.
     * The auto-pauser fires if EITHER:
     *  - lifetime ratio (`count / deliveredCount`) > threshold AND lifetime
     *    delivered ≥ [pauseThresholdMinSends] (catches drift), OR
     *  - window ratio (`count_in_window / (sent_in_window + bounce_in_window
     *    + complaint_in_window)`) > threshold AND window total ≥
     *    [pauseThresholdMinSends] (catches surges that the lifetime check
     *    smooths over for large campaigns).
     *
     * Set to `0` to disable the window check and keep only the historical
     * lifetime semantic. Default `5` matches plan §11.5.
     */
    @field:Min(0)
    val pauseThresholdWindowMinutes: Int = 5,

    /** Per-recipient retry ceiling before marking FAILED. */
    @field:Min(1)
    val maxAttempts: Int = 3,

    /**
     * Allow-list of hosts for `<img src>` URLs in operator-authored campaign
     * bodies. CSV. Empty list (the default for `app.email.campaigns.allowed-image-hosts`)
     * means "accept anything jsoup permits" — only safe when there's a
     * separate content-review step before /schedule. Set in production to
     * prevent insider-threat tracking-pixel exfiltration (a compromised
     * ADMIN can embed `<img src="https://attacker.com/track">` and reveal
     * the IP + User-Agent of every recipient who opens the email).
     *
     * Comparison is case-insensitive on host name only (port + path
     * ignored). Subdomains DO NOT match — `cdn.qleex.com` does not match
     * `qleex.com`; list both explicitly if needed.
     */
    val allowedImageHosts: List<String> = emptyList(),
) {
    /**
     * B14 — Fail-fast guard. When the campaign engine is enabled in a
     * non-local profile (prod / staging / e2e-staging) with an empty allow-list,
     * Spring Boot startup aborts with a constraint violation. This converts a
     * silent insider-threat surface (any ADMIN can embed
     * `<img src="https://attacker.com/track">` and exfil recipient IPs) into a
     * loud deployment failure that ops must fix in Lockbox / env var before
     * the service even reaches READY.
     *
     * The `local` and `e2e` profiles are exempted because dev databases use
     * MockEmailProvider — no real recipients exist for the pixel to harvest.
     *
     * Reads `SPRING_PROFILES_ACTIVE` directly rather than through `@Value`
     * because @AssertTrue must be a pure method on the data class. Inputs
     * are not user-influenced; reading the env var here is safe.
     */
    @AssertTrue(message = "app.email.campaigns.allowed-image-hosts must be set in non-local profiles when enabled=true (B14)")
    fun isAllowedImageHostsValidWhenEnabled(): Boolean {
        if (!enabled) return true
        val activeProfile = (System.getenv("SPRING_PROFILES_ACTIVE") ?: "local").lowercase()
        if (activeProfile.contains("local") || activeProfile.contains("e2e")) return true
        return allowedImageHosts.isNotEmpty()
    }
}
