package com.qleex.analytics.alerting

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "alert_incidents")
class AlertIncident(
    @Column(name = "indicator_name", nullable = false)
    val indicatorName: String,

    @Column(nullable = false)
    var severity: String,

    @Column(name = "current_value", nullable = false)
    var currentValue: Long,

    @Column(nullable = false)
    var threshold: Long,

    @Column(name = "policy_version", nullable = false)
    val policyVersion: Int = 1,

    @Column(name = "started_at", nullable = false, updatable = false)
    val startedAt: Instant = Instant.now(),

    @Column(name = "resolved_at")
    var resolvedAt: Instant? = null,

    @Column(name = "last_evaluated_at", nullable = false)
    var lastEvaluatedAt: Instant = Instant.now(),

    @Column(name = "grace_remaining", nullable = false)
    var graceRemaining: Int = 0,

    @Column(name = "notification_sent_at")
    var notificationSentAt: Instant? = null,

    @Column(name = "notification_attempts", nullable = false)
    var notificationAttempts: Int = 0,

    @Column(name = "recovery_sent_at")
    var recoverySentAt: Instant? = null,

    @Column(name = "acknowledged_at")
    var acknowledgedAt: Instant? = null,

    @Column(name = "acknowledged_by")
    var acknowledgedBy: UUID? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
