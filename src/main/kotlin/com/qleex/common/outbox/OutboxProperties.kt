package com.qleex.common.outbox

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Wave 2c — outbox runtime properties.
 *
 * Default `perHandlerProcessingEnabled = false` mirrors the
 * PaymentsFeatureFlag pattern: the new behaviour ships dark, the prod
 * flip is a separate operational task, and `application-prod.yml`
 * overrides anything otherwise.
 */
@ConfigurationProperties(prefix = "app.outbox")
data class OutboxProperties(
    /**
     * When true, [OutboxProcessingService] takes the per-handler dedup
     * path: handlers that succeed are recorded in `outbox_handler_runs`
     * and skipped on replay, handlers that fail are retried in isolation
     * without re-firing the successful ones. When false, the existing
     * all-or-nothing semantic applies.
     *
     * Wave 2b.5 made all 6 previously non-idempotent handlers safe under
     * retry; this gate is what flips the semantic. Flip only after a
     * 7-day staging soak (see plan §Wave 2c).
     */
    val perHandlerProcessingEnabled: Boolean = false,

    /**
     * H1 (V70) — max events claimed per [OutboxProcessingService.processEvents]
     * tick. Each claimed event is processed in its own transaction, so this bounds
     * how many events one scheduler tick works through (and, transitively, how long
     * the loop runs when a downstream provider is degraded) — NOT the lock-hold
     * window, which is now just the short claim transaction. Kept modest so a slow
     * provider can't make a single tick run unboundedly; the 5s scheduler cadence
     * drains any backlog across subsequent ticks.
     */
    val claimBatchSize: Int = 50,

    /**
     * H1 (V70) — visibility window, in seconds, for a claimed-but-unprocessed event.
     * The claim query skips rows claimed more recently than this; a claim older than
     * this (a crashed/stalled processor) is reclaimed and retried. Must comfortably
     * exceed the worst-case processing time of a single event's handlers (seconds),
     * so a healthy processor always finishes before its claim expires — otherwise a
     * second processor could reclaim and double-dispatch. 5 minutes gives wide
     * margin over per-event handler latency.
     */
    val claimVisibilityTimeoutSeconds: Long = 300,
)
