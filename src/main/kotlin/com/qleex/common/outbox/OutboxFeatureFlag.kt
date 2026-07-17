package com.qleex.common.outbox

import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Wave 2c — outbox runtime gates.
 *
 * Mirrors the [com.qleex.payments.PaymentsFeatureFlag] pattern: a thin
 * read-only facade over [OutboxProperties] so call-sites don't reach
 * into the properties bean directly and so the gate has one searchable
 * name.
 */
@Component
class OutboxFeatureFlag(private val props: OutboxProperties) {
    val isPerHandlerProcessingEnabled: Boolean get() = props.perHandlerProcessingEnabled

    /** H1 (V70) — batch size for the two-phase claim loop. */
    val claimBatchSize: Int get() = props.claimBatchSize

    /** H1 (V70) — visibility window before a stale claim is reclaimed. */
    val claimVisibilityTimeout: Duration get() = Duration.ofSeconds(props.claimVisibilityTimeoutSeconds)
}
