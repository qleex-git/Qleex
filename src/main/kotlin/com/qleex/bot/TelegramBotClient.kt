package com.qleex.bot

import com.qleex.bot.dto.TelegramUpdatesResponse
import org.slf4j.LoggerFactory
import org.springframework.web.client.RestClient

class TelegramBotClient(
    private val botToken: String,
) {
    companion object {
        const val MAX_MESSAGE_LENGTH = 4096
    }

    private val log = LoggerFactory.getLogger(TelegramBotClient::class.java)

    val isConfigured: Boolean get() = botToken.isNotBlank()

    private val client: RestClient by lazy {
        RestClient.builder()
            .baseUrl("https://api.telegram.org/bot$botToken")
            .requestFactory(
                org.springframework.http.client.JdkClientHttpRequestFactory(
                    java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(5))
                        .build(),
                ).also { it.setReadTimeout(java.time.Duration.ofSeconds(30)) }
            )
            .build()
    }

    private fun truncateMessage(text: String): String {
        if (text.length <= MAX_MESSAGE_LENGTH) return text
        log.debug("Truncating message from {} to {} chars", text.length, MAX_MESSAGE_LENGTH)
        return text.take(MAX_MESSAGE_LENGTH)
    }

    fun sendMessage(chatId: Long, text: String) {
        if (!isConfigured) return
        try {
            client.post()
                .uri("/sendMessage")
                .body(mapOf("chat_id" to chatId, "text" to truncateMessage(text), "parse_mode" to "HTML"))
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
                "text" to truncateMessage(text),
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

    fun setChatMenuButton(chatId: Long, webAppUrl: String, text: String) {
        if (!isConfigured) return
        val normalizedUrl = webAppUrl.trim()
        val normalizedText = text.trim()
        if (normalizedUrl.isBlank() || normalizedText.isBlank()) return
        try {
            client.post()
                .uri("/setChatMenuButton")
                .body(mapOf(
                    "chat_id" to chatId,
                    "menu_button" to mapOf(
                        "type" to "web_app",
                        "text" to normalizedText,
                        "web_app" to mapOf("url" to normalizedUrl)
                    )
                ))
                .retrieve()
                .toBodilessEntity()
        } catch (ex: Exception) {
            log.warn("Failed to setChatMenuButton for chatId={}, url={}: {}", chatId, normalizedUrl, ex.message)
        }
    }

    fun getUpdates(offset: Long, timeout: Int = 25): TelegramUpdatesResponse = client.get()
        .uri("/getUpdates?offset=$offset&timeout=$timeout&allowed_updates=[\"message\"]")
        .retrieve()
        .body(TelegramUpdatesResponse::class.java)
        ?: TelegramUpdatesResponse(ok = false)
}
