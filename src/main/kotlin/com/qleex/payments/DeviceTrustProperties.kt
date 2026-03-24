package com.qleex.payments

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.payments.device-trust")
data class DeviceTrustProperties(
    @field:Positive val trustDurationDays: Long = 90,
    @field:Positive val inactivityThresholdDays: Long = 90,
    @field:Positive val maxConsecutiveFailures: Int = 3,
    @field:Positive val maxTrustedDevicesPerUser: Int = 5,
    @field:Positive val bindingExpirationMinutes: Long = 30,
    @field:Positive val reconfirmationExpirationMinutes: Long = 30,
)
