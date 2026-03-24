package com.qleex.consent

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.consent")
data class ConsentProperties(
    val enabled: Boolean = true,
    @field:Positive val policyVersion: Int = 1,
    val enforceOnAnalytics: Boolean = true,
)
