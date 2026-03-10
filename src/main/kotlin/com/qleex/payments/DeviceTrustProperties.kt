package com.qleex.payments

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.payments.device-trust")
data class DeviceTrustProperties(
    val trustDurationDays: Long = 90,
    val inactivityThresholdDays: Long = 90,
    val maxConsecutiveFailures: Int = 3,
    val maxTrustedDevicesPerUser: Int = 5,
    val bindingExpirationMinutes: Long = 30,
    val reconfirmationExpirationMinutes: Long = 30,
)
