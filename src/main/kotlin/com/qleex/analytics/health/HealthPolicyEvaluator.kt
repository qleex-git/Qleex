package com.qleex.analytics.health

import com.qleex.analytics.dto.HealthIndicator
import com.qleex.analytics.dto.OperationalHealthDto
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Evaluates raw health facts against configurable thresholds.
 * Produces severity levels and overall status.
 */
@Component
class HealthPolicyEvaluator(private val props: HealthPolicyProperties) {

    fun evaluate(facts: HealthFactCollector.HealthFacts): OperationalHealthDto {
        val indicators = listOf(
            indicator("stuck_creating_payments", facts.stuckCreatingPayments, props.stuckCreatingWarning, props.stuckCreatingCritical),
            indicator("stuck_pending_payments", facts.stuckPendingPayments, props.stuckPendingWarning, props.stuckPendingCritical),
            indicator("stuck_authorized_payments", facts.stuckAuthorizedPayments, props.stuckAuthorizedWarning, props.stuckAuthorizedCritical),
            indicator("outbox_backlog", facts.outboxBacklog, props.outboxBacklogWarning, props.outboxBacklogCritical),
            indicator("unconfirmed_stale_bookings", facts.unconfirmedStaleBookings, props.unconfirmedStaleWarning, props.unconfirmedStaleCritical),
            indicator("failed_deliveries_24h", facts.failedDeliveries24h, props.failedDeliveriesWarning, props.failedDeliveriesCritical),
            indicator("pending_payouts", facts.pendingPayouts, props.pendingPayoutsWarning, props.pendingPayoutsCritical),
            indicator("webhook_backlog", facts.webhookBacklog, props.webhookBacklogWarning, props.webhookBacklogCritical),
        )

        // Outbox age is a special case: only critical (no warning level)
        val outboxAgeSeverity = if (facts.outboxOldestMinutes != null &&
            facts.outboxOldestMinutes >= props.outboxAgeMinutesCritical) "critical" else "healthy"

        val allSeverities = indicators.map { it.severity } + outboxAgeSeverity

        val overallStatus = when {
            allSeverities.any { it == "critical" } -> "critical"
            allSeverities.any { it == "warning" } -> "warning"
            else -> "healthy"
        }

        return OperationalHealthDto(
            status = overallStatus,
            indicators = indicators,
            outboxOldestMinutes = facts.outboxOldestMinutes,
            generatedAt = Instant.now(),
        )
    }

    private fun indicator(name: String, value: Long, warnThreshold: Int, critThreshold: Int): HealthIndicator {
        val severity = when {
            value >= critThreshold -> "critical"
            value >= warnThreshold -> "warning"
            else -> "healthy"
        }
        return HealthIndicator(
            name = name,
            value = value,
            threshold = warnThreshold.toLong(),
            severity = severity,
        )
    }
}
