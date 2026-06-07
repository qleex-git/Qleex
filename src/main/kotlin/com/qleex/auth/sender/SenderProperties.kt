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
        // Auth: if [login] is set, authenticate with login+password (cabinet
        // credentials); otherwise fall back to [apikey] (Settings → API). This
        // mirrors the official smsc.ru client — an empty login means the secret
        // is treated as an apikey. login+psw is the verified-working path for the
        // `qleex` account; the apikey path stays supported for least-coupling.
        val login: String = "",
        val password: String = "",
        val apikey: String = "",
        // Empty by default — application.yml binds `${SMSC_RU_SENDER:}` (blank
        // until a Latin sender ID is registered with smsc.ru). The binding always
        // wins over this default, so keep it empty to reflect the real runtime value.
        val sender: String = "",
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
