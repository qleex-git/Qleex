package com.qleex.analytics.health

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Externalized thresholds for operational health evaluation.
 * Override in application.yml via app.health.* keys.
 */
@Validated
@ConfigurationProperties("app.health")
data class HealthPolicyProperties(
    @field:Min(0) val stuckCreatingWarning: Int = 5,
    @field:Min(0) val stuckCreatingCritical: Int = 20,
    @field:Min(0) val stuckPendingWarning: Int = 3,
    @field:Min(0) val stuckPendingCritical: Int = 10,
    @field:Min(0) val stuckAuthorizedWarning: Int = 2,
    @field:Min(0) val stuckAuthorizedCritical: Int = 5,
    @field:Min(0) val outboxBacklogWarning: Int = 100,
    @field:Min(0) val outboxBacklogCritical: Int = 500,
    @field:Min(0) val outboxAgeMinutesCritical: Double = 5.0,
    @field:Min(0) val unconfirmedStaleWarning: Int = 10,
    @field:Min(0) val unconfirmedStaleCritical: Int = 50,
    @field:Min(0) val failedDeliveriesWarning: Int = 50,
    @field:Min(0) val failedDeliveriesCritical: Int = 200,
    @field:Min(0) val pendingPayoutsWarning: Int = 20,
    @field:Min(0) val pendingPayoutsCritical: Int = 100,
    @field:Min(0) val webhookBacklogWarning: Int = 50,
    @field:Min(0) val webhookBacklogCritical: Int = 200,
    // Stage 2 §6 — mass-revoke anomaly thresholds. Counts ACTORS who
    // burst-revoked (≥ 5 SESSIONS_REVOKED_OTHER in 15min). WARN at 1 (a
    // single suspicious actor), CRITICAL at 3 (coordinated takeover
    // signature — multiple accounts hit in the same window).
    @field:Min(0) val sessionsRevokeBurstWarning: Int = 1,
    @field:Min(0) val sessionsRevokeBurstCritical: Int = 3,
    // Phase A4 — audit-chain breach alert. ANY tampered row in the last
    // 7d is CRITICAL (warn==crit==1 → severity ladder jumps straight to
    // CRITICAL because `>= critThreshold` is checked first). There is no
    // legitimate non-tampered cause: V25's RLS blocks app-side updates,
    // so a hit means a postgres-superuser direct DB write — security
    // incident, page immediately.
    @field:Min(0) val auditChainTamperedWarning: Int = 1,
    @field:Min(0) val auditChainTamperedCritical: Int = 1,
)
