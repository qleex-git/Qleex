package com.qleex.payments.provider

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("app.payments.yookassa")
data class YooKassaProperties(
    val shopId: String = "",
    val secretKey: String = "",
    val returnUrl: String = "https://qleex.app/booking/success",
    val webhookAllowedCidrs: List<String> = listOf(
        "185.71.76.0/27",
        "185.71.77.0/27",
        "77.75.153.0/25",
        "77.75.156.11/32",
        "77.75.156.35/32",
        "77.75.154.128/25",
        "2a02:5180::/32",
    ),
)
