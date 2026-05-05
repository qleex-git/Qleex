package com.qleex.payments

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.payments")
data class PaymentFlowProperties(
    // Payments rail OFF by default — keeps offline-settlement-mode safe even if
    // application.yml override is missing. Flip via APP_PAYMENTS_ENABLED=true.
    val enabled: Boolean = false,
    val fullCardEnabled: Boolean = false,
    @field:Min(1) @field:Max(100)
    val depositPercent: Int = 20,
    val provider: String = "STUB",
)
