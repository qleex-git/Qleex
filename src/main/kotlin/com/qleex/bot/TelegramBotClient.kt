package com.qleex.bot

import com.qleex.bot.dto.TelegramUpdatesResponse
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient

@Component
class TelegramBotClient(
    @Value("\${app.telegram.bot-token:}") private val botToken: String,
) {
    private val log = LoggerFactory.getLogger(TelegramBotClient::class.java)

    val isConfigured: Boolean get() = botToken.isNotBlank()

    private val client: RestClient by lazy {
        RestClient.builder()
            .baseUrl("https://api.telegram.org/bot$botToken")
            .build()
    }

    fun sendMessage(chatId: Long, text: String) {
        if (!isConfigured) return
        try {
            client.post()
                .uri("/sendMessage")
                .body(mapOf("chat_id" to chatId, "text" to text, "parse_mode" to "HTML"))
                .retrieve()
                .toBodilessEntity()
        } catch (ex: Exception) {
            log.warn("Failed to send Telegram message to chatId={}: {}", chatId, ex.message)
        }
    }

    fun sendMessageWithWebAppButton(chatId: Long, text: String, buttonText: String, webAppUrl: String) {
        if (!isConfigured) return
        try {
            val body = mapOf(
                "chat_id" to chatId,
                "text" to text,
                "parse_mode" to "HTML",
                "reply_markup" to mapOf(
                    "inline_keyboard" to listOf(
                        listOf(mapOf("text" to buttonText, "web_app" to mapOf("url" to webAppUrl)))
                    )
                )
            )
            client.post()
                .uri("/sendMessage")
                .body(body)
                .retrieve()
                .toBodilessEntity()
        } catch (ex: Exception) {
            log.warn("Failed to send Telegram message with button to chatId={}: {}", chatId, ex.message)
        }
    }

    fun getUpdates(offset: Long, timeout: Int = 25): TelegramUpdatesResponse {
        return client.get()
            .uri("/getUpdates?offset=$offset&timeout=$timeout&allowed_updates=[\"message\"]")
            .retrieve()
            .body(TelegramUpdatesResponse::class.java)
            ?: TelegramUpdatesResponse(ok = false)
    }
}
