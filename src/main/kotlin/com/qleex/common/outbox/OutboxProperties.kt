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
)
