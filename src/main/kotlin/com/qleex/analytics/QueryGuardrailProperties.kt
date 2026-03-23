package com.qleex.analytics

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.analytics.query")
data class QueryGuardrailProperties(
    val maxRangeDays: Int = 90,
    val defaultRangeDays: Int = 30,
    val slowThresholdMs: Long = 3000,
) {
    @PostConstruct
    fun validate() {
        require(defaultRangeDays in 1..maxRangeDays) {
            "defaultRangeDays ($defaultRangeDays) must be in 1..$maxRangeDays"
        }
    }
}
