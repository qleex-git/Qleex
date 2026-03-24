package com.qleex.bot

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.telegram")
data class TelegramBotProperties(
    val clientBot: BotConfig = BotConfig(),
    val masterBot: BotConfig = BotConfig(),
) {
    data class BotConfig(
        val token: String = "",
        val username: String = "",
        val miniAppUrl: String = "",
    ) {
        val isConfigured: Boolean get() = token.isNotBlank()
    }

    fun configFor(ctx: BotContext): BotConfig = when (ctx) {
        BotContext.CLIENT -> clientBot
        BotContext.MASTER -> masterBot
    }
}
