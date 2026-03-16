package com.qleex.payments

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.payments")
data class PaymentFlowProperties(
    val fullCardEnabled: Boolean = false,
    val depositPercent: Int = 20,
)
