package com.qleex.retention

import java.time.Instant

/**
 * Domain-owned retention rule. Each PII-bearing or short-lived
 * table contributes one policy bean; [RetentionScheduler] iterates
 * them at the cron tick.
 *
 * Design:
 *   - The scheduler is dumb — it doesn't know about webhook_events,
 *     otp_codes, telegram_login_sessions, or refresh_tokens. Each
 *     domain owns its own retention policy bean and registers it via
 *     `@Component`.
 *   - Implementations carry their own `@Value`-injected retention
 *     window (often per-domain prefix). The scheduler just calls
 *     `cleanup(now)` and aggregates counts.
 *   - Cleanup is bulk-DELETE and runs in the implementation's own
 *     transaction. No shared transaction across policies — one
 *     domain's failure shouldn't roll back another's cleanup.
 *
 * Replaces the god-class `DataRetentionScheduler` (W3.9 part 3).
 */
interface RetentionPolicy {

    /** Stable identifier — used as Micrometer tag and log marker. */
    val name: String

    /**
     * Run the cleanup. Must be transactional in the implementation
     * (Spring Data `@Modifying` queries take care of that for simple
     * deletes; explicit `@Transactional` for service-mediated paths).
     *
     * @param now Wall-clock instant to anchor cutoff arithmetic.
     *            Always pass [java.time.Clock]-derived value, never
     *            Instant.now() directly — keeps tests deterministic.
     * @return Number of rows deleted across this policy's cleanup
     *         (single counter; sum of all internal sub-cleanups if
     *         the policy bundles related tables, e.g. webhook
     *         success+dead-letter under one policy bean).
     */
    fun cleanup(now: Instant): Int
}
