package com.qleex.notifications.push

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.push")
data class WebPushProperties(
    val enabled: Boolean = false,
    val web: WebConfig = WebConfig(),
    @field:Positive val maxEndpointsPerUser: Int = 10,
    @field:Positive val ttlSeconds: Int = 86400,
    @field:Positive val staleDays: Int = 90,
    @field:Positive val maxFailureCount: Int = 5,
) {
    data class WebConfig(
        val enabled: Boolean = false,
        val publicKey: String = "",
        val privateKey: String = "",
        val subject: String = "mailto:push@qleex.com",
    )
}
