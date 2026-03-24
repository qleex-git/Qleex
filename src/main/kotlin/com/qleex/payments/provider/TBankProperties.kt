package com.qleex.payments.provider

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties("app.payments.tbank")
data class TBankProperties(
    val terminalKey: String = "",
    val password: String = "",
    val baseUrl: String = "https://securepay.tinkoff.ru",
    val returnUrl: String = "",
    val successUrl: String = "",
    val failUrl: String = "",
    val notificationUrl: String = "",
    val holdDurationDays: Int = 7,
    val webhookAllowedIps: List<String> = emptyList(),
    val allowedPaymentHosts: Set<String> = setOf("securepay.tinkoff.ru", "rest-api-test.tinkoff.ru"),
)
