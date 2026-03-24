package com.qleex.analytics

import jakarta.annotation.PostConstruct
import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.analytics.query")
data class QueryGuardrailProperties(
    @field:Positive val maxRangeDays: Int = 90,
    @field:Positive val defaultRangeDays: Int = 30,
    val slowThresholdMs: Long = 3000,
) {
    @PostConstruct
    fun validate() {
        require(defaultRangeDays in 1..maxRangeDays) {
            "defaultRangeDays ($defaultRangeDays) must be in 1..$maxRangeDays"
        }
    }
}
