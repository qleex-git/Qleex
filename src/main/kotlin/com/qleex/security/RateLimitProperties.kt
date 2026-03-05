package com.qleex.security

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.rate-limit")
data class RateLimitProperties(
    val enabled: Boolean = true,
    val maxBuckets: Long = 100_000,
    val bucketTtlMinutes: Long = 15,
)
