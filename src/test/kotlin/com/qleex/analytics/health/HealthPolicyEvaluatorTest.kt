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

    private fun zeroFacts(burstActors: Long): HealthFactCollector.HealthFacts =
        HealthFactCollector.HealthFacts(
            stuckCreatingPayments = 0,
            stuckPendingPayments = 0,
            stuckAuthorizedPayments = 0,
            outboxBacklog = 0,
            outboxOldestMinutes = null,
            unconfirmedStaleBookings = 0,
            failedDeliveries24h = 0,
            pendingPayouts = 0,
            webhookBacklog = 0,
            sessionsRevokeBurstActors15m = burstActors,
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
        val result = evaluator.evaluate(zeroFacts(1))
        assertEquals(AlertSeverity.WARNING, result.status)
    }
}
