package com.qleex.auth

import jakarta.validation.constraints.Min
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.auth.telegram-mini-app")
data class TelegramMiniAppProperties(
    @field:Min(30)
    val initDataTtlSeconds: Int = 300,
    val enabled: Boolean = true,
)
