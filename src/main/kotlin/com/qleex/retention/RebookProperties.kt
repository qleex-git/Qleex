package com.qleex.retention

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.rebook")
data class RebookProperties(
    val enabled: Boolean = true,
    @field:Positive val overdueThresholdDays: Int = 7,
    @field:Positive val cooldownDays: Int = 14,
    val preFilterDays: Int = 30,
    @field:Positive val batchSize: Int = 100,
    @field:Positive val maxPerRun: Int = 500,
    @field:Positive val dailyPerClientCap: Int = 1,
    @field:Min(0) @field:Max(23) val quietHoursStart: Int = 10,
    @field:Min(0) @field:Max(23) val quietHoursEnd: Int = 20,
    @field:Positive val slotLookaheadDays: Int = 14,
)
