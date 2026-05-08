package com.qleex.auth.sender

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.auth.senders")
data class SenderProperties(
    val telegramGateway: TelegramGatewayProps = TelegramGatewayProps(),
    val smscRu: SmscRuProps = SmscRuProps(),
    val smtp: SmtpProps = SmtpProps(),
) {
    data class TelegramGatewayProps(
        val enabled: Boolean = false,
        val token: String = "",
        val baseUrl: String = "https://gatewayapi.telegram.org",
        val ttlSeconds: Int = 300,
        val callbackUrl: String = "",
        val fallbackMode: FallbackMode = FallbackMode.AFTER_DELAY,
        val fallbackDelaySeconds: Long = 30,
    ) {
        init {
            require(ttlSeconds in 30..3600) {
                "Telegram Gateway ttlSeconds must be 30-3600 (got $ttlSeconds)"
            }
        }
    }

    data class SmscRuProps(
        val enabled: Boolean = false,
        val apikey: String = "",
        val sender: String = "Qleex",
        val baseUrl: String = "https://smsc.ru",
    )

    data class SmtpProps(
        val fromAddress: String = "noreply@qleex.com",
        val fromName: String = "Qleex",
        val replyTo: String = "support@qleex.com",
    )

    enum class FallbackMode {
        DISABLED,
        ON_ERROR,
        AFTER_DELAY,
    }
}
