package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.auth.staff")
data class StaffAuthProperties(
    val maxFailedAttempts: Int = 5,
    val lockoutDurationMinutes: Long = 30,
    val passwordMinLength: Int = 12,
    val passwordMaxLength: Int = 128,
)
