package com.qleex.retention

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.rebook")
data class RebookProperties(
    val enabled: Boolean = true,
    val overdueThresholdDays: Int = 7,
    val cooldownDays: Int = 14,
    val preFilterDays: Int = 30,
    val batchSize: Int = 100,
    val maxPerRun: Int = 500,
    val dailyPerClientCap: Int = 1,
    val quietHoursStart: Int = 10,
    val quietHoursEnd: Int = 20,
    val slotLookaheadDays: Int = 14,
)
