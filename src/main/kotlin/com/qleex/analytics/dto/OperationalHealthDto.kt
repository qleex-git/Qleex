package com.qleex.analytics.dto

import java.time.Instant

data class OperationalHealthDto(
    val status: String,
    val indicators: List<HealthIndicator>,
    val outboxOldestMinutes: Double?,
    val generatedAt: Instant,
)

data class HealthIndicator(
    val name: String,
    val value: Long,
    val threshold: Long,
    val severity: String,
)
