package com.qleex.analytics.alerting

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.alerting")
data class AlertingProperties(
    val enabled: Boolean = false,
    val adminChatIds: List<Long> = emptyList(),
    @field:Positive val graceEvaluations: Int = 2,
    @field:Positive val maxNotificationRetries: Int = 3,
    @field:Positive val policyVersion: Int = 1,
)
