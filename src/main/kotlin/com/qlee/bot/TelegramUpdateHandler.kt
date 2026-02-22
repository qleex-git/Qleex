package com.qlee.bot

import com.qlee.bot.dto.TelegramUpdate
import com.qlee.users.enums.AuthProvider
import com.qlee.users.repository.TelegramLinkTokenRepository
import com.qlee.users.repository.UserAuthIdentityRepository
import com.qlee.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class TelegramUpdateHandler(
    private val telegramBotClient: TelegramBotClient,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val telegramLinkTokenRepository: TelegramLinkTokenRepository,
) {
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

        if (param.startsWith("link_")) {
            handleLinkToken(param.removePrefix("link_"), chatId)
            return
        }

        // Auto-link if user already has a Telegram auth identity
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserId(AuthProvider.TELEGRAM, telegramUserId.toString())

        if (identity != null) {
            val user = identity.user
            if (user.telegramChatId != chatId) {
                user.telegramChatId = chatId
                userRepository.save(user)
                log.info("Linked telegramChatId={} to userId={} via /start", chatId, user.id)
            }
            telegramBotClient.sendMessage(chatId, "👋 Добро пожаловать! Уведомления подключены — вы будете получать их здесь.")
        } else {
            telegramBotClient.sendMessage(
                chatId,
                "👋 Привет! Войдите в приложение Qlee и привяжите Telegram в настройках, чтобы получать уведомления о записях."
            )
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
        user.telegramChatId = chatId
        userRepository.save(user)

        linkToken.usedAt = Instant.now()
        telegramLinkTokenRepository.save(linkToken)

        log.info("Linked telegramChatId={} to userId={} via deep link token", chatId, user.id)
        telegramBotClient.sendMessage(chatId, "✅ Telegram успешно привязан! Теперь вы будете получать уведомления о записях.")
    }
}
