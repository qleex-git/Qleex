package com.qleex.analytics.health

import com.qleex.analytics.alerting.AlertSeverity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Stage 2 §6 closure — verifies the mass-revoke anomaly indicator is
 * wired and crosses thresholds correctly.
 *
 * The full evaluator is exercised against multiple indicators; this
 * test focuses on the new `sessions_revoke_burst_15m` row.
 */
class HealthPolicyEvaluatorTest {

    private val defaultProps = HealthPolicyProperties()
    private val evaluator = HealthPolicyEvaluator(defaultProps)

    private fun zeroFacts(
        burstActors: Long = 0,
        auditChainTampered: Long = 0,
        outboxOldestMinutes: Double? = null,
    ): HealthFactCollector.HealthFacts =
        HealthFactCollector.HealthFacts(
            stuckCreatingPayments = 0,
            stuckPendingPayments = 0,
            stuckAuthorizedPayments = 0,
            outboxBacklog = 0,
            outboxOldestMinutes = outboxOldestMinutes,
            unconfirmedStaleBookings = 0,
            failedDeliveries24h = 0,
            pendingPayouts = 0,
            webhookBacklog = 0,
            sessionsRevokeBurstActors15m = burstActors,
            auditChainTamperedRecent = auditChainTampered,
        )

    private fun burst(actors: Long): String =
        evaluator.evaluate(zeroFacts(actors)).indicators
            .single { it.name == "sessions_revoke_burst_15m" }
            .severity

    @Test
    fun `zero burst actors stays HEALTHY`() {
        assertEquals(AlertSeverity.HEALTHY, burst(0))
    }

    @Test
    fun `one burst actor crosses to WARNING (one suspicious actor)`() {
        // Threshold: sessionsRevokeBurstWarning = 1
        assertEquals(AlertSeverity.WARNING, burst(1))
    }

    @Test
    fun `two burst actors stays WARNING (below critical)`() {
        assertEquals(AlertSeverity.WARNING, burst(2))
    }

    @Test
    fun `three burst actors crosses to CRITICAL (coordinated takeover signature)`() {
        // Threshold: sessionsRevokeBurstCritical = 3
        assertEquals(AlertSeverity.CRITICAL, burst(3))
    }

    @Test
    fun `indicator is included in overall status calculation`() {
        // With 1 burst actor and everything else zero, overall status
        // must reflect the WARNING (proves the indicator is in the list).
        val result = evaluator.evaluate(zeroFacts(burstActors = 1))
        assertEquals(AlertSeverity.WARNING, result.status)
    }

    // Phase A4 — audit hash-chain breach indicator (default warn==crit==1
    // means any tamper → CRITICAL).

    @Test
    fun `audit-chain zero tampered stays HEALTHY`() {
        val result = evaluator.evaluate(zeroFacts(auditChainTampered = 0))
            .indicators.single { it.name == "audit_chain_tampered_7d" }
        assertEquals(AlertSeverity.HEALTHY, result.severity)
    }

    @Test
    fun `audit-chain one tampered row crosses to CRITICAL immediately`() {
        // No WARNING level — direct CRITICAL for any breach.
        val result = evaluator.evaluate(zeroFacts(auditChainTampered = 1))
            .indicators.single { it.name == "audit_chain_tampered_7d" }
        assertEquals(AlertSeverity.CRITICAL, result.severity)
    }

    @Test
    fun `audit-chain breach drives overall status to CRITICAL`() {
        // Confirms the breach indicator participates in overall rollup.
        val result = evaluator.evaluate(zeroFacts(auditChainTampered = 1))
        assertEquals(AlertSeverity.CRITICAL, result.status)
    }

    // Regression — a stale outbox used to flip overall status to CRITICAL WITHOUT a matching indicator
    // (it was the only severity source kept out of `indicators`), so the admin dashboard rendered
    // "Критические проблемы" with no detail. It is now a first-class indicator.

    @Test
    fun `stale outbox surfaces an outbox_oldest_minutes CRITICAL indicator AND drives overall CRITICAL`() {
        val result = evaluator.evaluate(zeroFacts(outboxOldestMinutes = 7.0)) // default crit threshold = 5.0
        val ind = result.indicators.single { it.name == "outbox_oldest_minutes" }
        assertEquals(AlertSeverity.CRITICAL, ind.severity)
        assertEquals(AlertSeverity.CRITICAL, result.status)
    }

    @Test
    fun `an overall CRITICAL status always has a non-healthy indicator to explain it`() {
        // The actual bug: a critical status must never be 'unexplained' on the dashboard.
        val result = evaluator.evaluate(zeroFacts(outboxOldestMinutes = 9.0))
        assertEquals(AlertSeverity.CRITICAL, result.status)
        assertEquals(true, result.indicators.any { it.severity != AlertSeverity.HEALTHY })
    }

    @Test
    fun `a fresh outbox keeps the outbox_oldest_minutes indicator HEALTHY`() {
        val ind = evaluator.evaluate(zeroFacts(outboxOldestMinutes = 1.0))
            .indicators.single { it.name == "outbox_oldest_minutes" }
        assertEquals(AlertSeverity.HEALTHY, ind.severity)
    }

    @Test
    fun `a null (empty) outbox age keeps the outbox_oldest_minutes indicator HEALTHY`() {
        val ind = evaluator.evaluate(zeroFacts(outboxOldestMinutes = null))
            .indicators.single { it.name == "outbox_oldest_minutes" }
        assertEquals(AlertSeverity.HEALTHY, ind.severity)
    }
}
