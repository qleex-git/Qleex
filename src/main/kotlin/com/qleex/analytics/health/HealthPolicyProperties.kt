package com.qleex.analytics.health

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Externalized thresholds for operational health evaluation.
 * Override in application.yml via app.health.* keys.
 */
@ConfigurationProperties("app.health")
data class HealthPolicyProperties(
    val stuckCreatingWarning: Int = 5,
    val stuckCreatingCritical: Int = 20,
    val stuckPendingWarning: Int = 3,
    val stuckPendingCritical: Int = 10,
    val stuckAuthorizedWarning: Int = 2,
    val stuckAuthorizedCritical: Int = 5,
    val outboxBacklogWarning: Int = 100,
    val outboxBacklogCritical: Int = 500,
    val outboxAgeMinutesCritical: Double = 5.0,
    val unconfirmedStaleWarning: Int = 10,
    val unconfirmedStaleCritical: Int = 50,
    val failedDeliveriesWarning: Int = 50,
    val failedDeliveriesCritical: Int = 200,
    val pendingPayoutsWarning: Int = 20,
    val pendingPayoutsCritical: Int = 100,
    val webhookBacklogWarning: Int = 50,
    val webhookBacklogCritical: Int = 200,
)
