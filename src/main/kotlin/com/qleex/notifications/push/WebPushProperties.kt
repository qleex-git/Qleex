package com.qleex.notifications.push

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.push")
data class WebPushProperties(
    val enabled: Boolean = false,
    val web: WebConfig = WebConfig(),
    val maxEndpointsPerUser: Int = 10,
    val ttlSeconds: Int = 86400,
    val staleDays: Int = 90,
    val maxFailureCount: Int = 5,
) {
    data class WebConfig(
        val enabled: Boolean = false,
        val publicKey: String = "",
        val privateKey: String = "",
        val subject: String = "mailto:push@qleex.com",
    )
}
