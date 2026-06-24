package com.qleex.analytics.health

import com.qleex.analytics.alerting.AlertSeverity.CRITICAL
import com.qleex.analytics.alerting.AlertSeverity.HEALTHY
import com.qleex.analytics.alerting.AlertSeverity.WARNING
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
            // Stage 2 §6 — mass-revoke anomaly. See HealthFactCollector
            // for the 15-min ≥ 5-revocations-per-actor SQL.
            indicator("sessions_revoke_burst_15m", facts.sessionsRevokeBurstActors15m, props.sessionsRevokeBurstWarning, props.sessionsRevokeBurstCritical),
            // Phase A4 — audit hash-chain breach (AuditHashVerifier hits).
            // warn==crit==1 means any breach is immediately CRITICAL.
            indicator("audit_chain_tampered_7d", facts.auditChainTamperedRecent, props.auditChainTamperedWarning, props.auditChainTamperedCritical),
            // Outbox oldest-age: critical-only (no warning band → warn==crit threshold). Surfaced as a
            // first-class indicator so a CRITICAL status is always EXPLAINED on the dashboard. Previously
            // this was the ONLY severity source kept OUT of `indicators`, so a stale outbox flipped the
            // overall status to critical while the UI's indicator list stayed empty → the admin dashboard
            // showed "Критические проблемы" with no detail. `null` age → 0 (healthy).
            outboxAgeIndicator(facts.outboxOldestMinutes, props.outboxAgeMinutesCritical),
        )

        // Overall status derives PURELY from the indicators above → it can never be critical/warning
        // without a matching indicator the dashboard can render.
        val overallStatus = when {
            indicators.any { it.severity == CRITICAL } -> CRITICAL
            indicators.any { it.severity == WARNING } -> WARNING
            else -> HEALTHY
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
            value >= critThreshold -> CRITICAL
            value >= warnThreshold -> WARNING
            else -> HEALTHY
        }
        return HealthIndicator(
            name = name,
            value = value,
            threshold = warnThreshold.toLong(),
            severity = severity,
        )
    }

    /**
     * Outbox oldest-age is Double minutes (the Long [indicator] helper can't take it) → a CRITICAL-only
     * indicator (no warning band). Severity uses the exact Double `>=` comparison; value/threshold are
     * truncated to whole minutes for display. `null` (empty outbox) → 0 → healthy.
     */
    private fun outboxAgeIndicator(oldestMinutes: Double?, critMinutes: Double): HealthIndicator {
        // Compare on whole-minute Longs so the dashboard's displayed value/threshold can NEVER look
        // inconsistent with the computed severity (a fractional threshold is floored to whole minutes).
        // For the default 5.0 this is identical to the original Double `>=` at integer minutes.
        val ageMin = (oldestMinutes ?: 0.0).toLong()
        val critMin = critMinutes.toLong()
        return HealthIndicator(
            name = "outbox_oldest_minutes",
            value = ageMin,
            threshold = critMin,
            severity = if (ageMin >= critMin) CRITICAL else HEALTHY,
        )
    }
}
