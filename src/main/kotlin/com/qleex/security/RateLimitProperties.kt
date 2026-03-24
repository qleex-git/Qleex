package com.qleex.security

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.rate-limit")
data class RateLimitProperties(
    val enabled: Boolean = true,
    @field:Positive val maxBuckets: Long = 100_000,
    @field:Positive val bucketTtlMinutes: Long = 15,
)
