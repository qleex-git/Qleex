package com.qleex.payments

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.payments.autopay")
data class AutopayProperties(
    val enabled: Boolean = true,
)
