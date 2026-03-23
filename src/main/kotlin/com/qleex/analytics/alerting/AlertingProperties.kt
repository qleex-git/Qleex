package com.qleex.analytics.alerting

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.alerting")
data class AlertingProperties(
    val enabled: Boolean = false,
    val adminChatIds: List<Long> = emptyList(),
    val graceEvaluations: Int = 2,
    val maxNotificationRetries: Int = 3,
    val policyVersion: Int = 1,
)
