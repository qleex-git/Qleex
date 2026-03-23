package com.qleex.analytics.alerting.dto

import com.qleex.analytics.alerting.AlertIncident
import java.time.Instant
import java.util.UUID

data class AlertIncidentDto(
    val id: UUID,
    val indicatorName: String,
    val severity: String,
    val currentValue: Long,
    val threshold: Long,
    val policyVersion: Int,
    val startedAt: Instant,
    val resolvedAt: Instant?,
    val lastEvaluatedAt: Instant,
    val notificationSentAt: Instant?,
    val graceRemaining: Int,
    val acknowledgedAt: Instant?,
)

fun AlertIncident.toDto() = AlertIncidentDto(
    id = id!!,
    indicatorName = indicatorName,
    severity = severity,
    currentValue = currentValue,
    threshold = threshold,
    policyVersion = policyVersion,
    startedAt = startedAt,
    resolvedAt = resolvedAt,
    lastEvaluatedAt = lastEvaluatedAt,
    notificationSentAt = notificationSentAt,
    graceRemaining = graceRemaining,
    acknowledgedAt = acknowledgedAt,
)
