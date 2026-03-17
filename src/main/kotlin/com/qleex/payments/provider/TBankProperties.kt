package com.qleex.payments.provider

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("app.payments.tbank")
data class TBankProperties(
    val terminalKey: String = "",
    val password: String = "",
    val returnUrl: String = "",
    val successUrl: String = "",
    val failUrl: String = "",
    val notificationUrl: String = "",
    val holdDurationDays: Int = 7,
    val webhookAllowedIps: List<String> = emptyList(),
)
