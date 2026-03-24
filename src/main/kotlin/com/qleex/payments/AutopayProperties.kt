package com.qleex.payments

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.payments.autopay")
data class AutopayProperties(
    val enabled: Boolean = true,
)
