package com.qleex.bot

import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.bot.dto.TelegramUpdate
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class TelegramUpdateHandler(
    private val telegramBotClient: TelegramBotClient,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val telegramLinkTokenRepository: TelegramLinkTokenRepository,
    @Value("\${app.telegram.mini-app-url:}") private val miniAppUrl: String,
) {
    @Autowired(required = false)
    private val telegramLoginService: TelegramLoginService? = null

    private val log = LoggerFactory.getLogger(TelegramUpdateHandler::class.java)

    @Transactional
    fun handle(update: TelegramUpdate) {
        val message = update.message ?: return
        val text = message.text?.trim() ?: return
        val chatId = message.chat.id
        val telegramUserId = message.from?.id ?: return

        when {
            text.startsWith("/start") -> handleStart(text, chatId, telegramUserId)
        }
    }

    private fun handleStart(text: String, chatId: Long, telegramUserId: Long) {
        val param = text.removePrefix("/start").trim()

        if (param.startsWith("login_")) {
            val token = param.removePrefix("login_")
            if (telegramLoginService != null) {
                telegramLoginService.handleBotCallback(token, chatId, telegramUserId)
            } else {
                telegramBotClient.sendMessage(chatId, "Вход через Telegram временно недоступен")
            }
            return
        }

        if (param.startsWith("link_")) {
            handleLinkToken(param.removePrefix("link_"), chatId)
            return
        }

        // Auto-link if user already has a Telegram auth identity
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserId(AuthProvider.TELEGRAM, telegramUserId.toString())

        if (identity != null) {
            val user = identity.user
            if (user.telegramClientChatId != chatId) {
                user.telegramClientChatId = chatId
                userRepository.save(user)
                log.info("Linked telegramClientChatId={} to userId={} via /start", chatId, user.id)
            }
            sendWelcome(chatId, returning = true)
        } else {
            sendWelcome(chatId, returning = false)
        }
    }

    private fun sendWelcome(chatId: Long, returning: Boolean) {
        val text = if (returning)
            "👋 С возвращением! Нажмите кнопку ниже, чтобы открыть Qleex."
        else
            "👋 Привет! Нажмите кнопку ниже, чтобы открыть Qleex и записаться к мастеру."

        if (miniAppUrl.isNotBlank()) {
            telegramBotClient.sendMessageWithWebAppButton(chatId, text, "Открыть Qleex", miniAppUrl)
        } else {
            telegramBotClient.sendMessage(chatId, text)
        }
    }

    private fun handleLinkToken(token: String, chatId: Long) {
        val linkToken = telegramLinkTokenRepository
            .findByTokenAndUsedAtIsNullAndExpiresAtAfter(token, Instant.now())

        if (linkToken == null) {
            telegramBotClient.sendMessage(chatId, "❌ Ссылка недействительна или истекла. Запросите новую в приложении.")
            return
        }

        val user = linkToken.user
        user.telegramClientChatId = chatId
        userRepository.save(user)

        linkToken.usedAt = Instant.now()
        telegramLinkTokenRepository.save(linkToken)

        log.info("Linked telegramClientChatId={} to userId={} via deep link token", chatId, user.id)
        telegramBotClient.sendMessage(chatId, "✅ Telegram успешно привязан! Теперь вы будете получать уведомления о записях.")
    }
}
