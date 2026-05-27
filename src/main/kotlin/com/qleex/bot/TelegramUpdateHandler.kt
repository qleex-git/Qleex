package com.qleex.bot

import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.bot.dto.TelegramUpdate
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Transactional
class TelegramUpdateHandler(
    val botContext: BotContext,
    private val telegramBotClient: TelegramBotClient,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val telegramLinkTokenRepository: TelegramLinkTokenRepository,
    private val miniAppUrl: String,
    private val telegramLoginService: TelegramLoginService?,
    private val clock: Clock,
    /**
     * Stage 4 — optional. When wired, link-token confirmation also creates
     * a verified `UserAuthIdentity(TELEGRAM, telegramUserId)` so the
     * connected-accounts surface lists Telegram. Nullable + defaulted-last
     * so existing wiring (TelegramBotConfig) keeps compiling unchanged;
     * production prod-config passes the bean once Stage 4 ships.
     */
    private val identityManagementService: com.qleex.auth.identity.IdentityManagementService? = null,
) {
    companion object {
        // login_ tokens: UUID.randomUUID().toString().replace("-", "") = 32 lowercase hex chars.
        // Intentionally lowercase-only — generation always produces lowercase.
        private val LOGIN_TOKEN_REGEX = Regex("^[0-9a-f]{32}$")

        // link_ tokens: safe charset, reasonable length
        private val LINK_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{1,100}$")
    }

    private val log = LoggerFactory.getLogger(TelegramUpdateHandler::class.java)

    @Transactional
    fun handle(update: TelegramUpdate) {
        val message = update.message ?: return
        val text = message.text?.trim() ?: return
        val chatId = message.chat.id
        val telegramUserId = message.from?.id ?: return

        // Only /start is command-handled — Telegram standard deep-link entry point.
        // All auth flows (login_, link_) use /start params.
        // Other messages/commands are intentionally ignored unless explicitly added.
        when {
            text.startsWith("/start") -> handleStart(text, chatId, telegramUserId)
        }
    }

    private fun handleStart(text: String, chatId: Long, telegramUserId: Long) {
        val param = text.removePrefix("/start").trim()

        if (param.startsWith("login_")) {
            val token = param.removePrefix("login_")
            if (!LOGIN_TOKEN_REGEX.matches(token)) {
                log.debug("Invalid login_ token format from chatId={}", chatId)
                return
            }
            if (telegramLoginService != null) {
                telegramLoginService.handleBotCallback(token, chatId, telegramUserId)
            } else {
                telegramBotClient.sendMessage(chatId, "Вход через Telegram временно недоступен")
            }
            return
        }

        if (param.startsWith("link_")) {
            val token = param.removePrefix("link_")
            if (!LINK_TOKEN_REGEX.matches(token)) {
                log.debug("Invalid link_ token format from chatId={}", chatId)
                return
            }
            handleLinkToken(token, chatId, telegramUserId)
            return
        }

        // Auto-link: if user previously authenticated via Telegram for this bot context,
        // bind their current chat to receive notifications without requiring a link token.
        // BotContext-scoped: no cross-context linking between CLIENT and MASTER.
        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.TELEGRAM, telegramUserId.toString(), botContext.toAccountContext()
            )

        if (identity != null) {
            linkChatId(identity.user, chatId)
            sendWelcome(chatId, returning = true)
        } else {
            sendWelcome(chatId, returning = false)
        }
    }

    private fun linkChatId(user: User, chatId: Long) {
        when (botContext) {
            BotContext.CLIENT -> {
                if (user.telegramClientChatId == chatId) return
                user.telegramClientChatId = chatId
            }
            BotContext.MASTER -> {
                if (user.telegramMasterChatId == chatId) return
                user.telegramMasterChatId = chatId
            }
        }
        userRepository.save(user)
        log.info(
            "Linked telegram{}ChatId={} to userId={}",
            botContext.name.lowercase().replaceFirstChar { it.uppercase() }, chatId, user.id
        )
    }

    private fun sendWelcome(chatId: Long, returning: Boolean) {
        val (text, buttonText) = when (botContext) {
            BotContext.CLIENT -> {
                val t = if (returning) "С возвращением! Нажмите кнопку ниже, чтобы открыть Qleex."
                else "Привет! Нажмите кнопку ниже, чтобы открыть Qleex и записаться к мастеру."
                t to "Открыть Qleex"
            }
            BotContext.MASTER -> {
                val t = if (returning) "С возвращением! Нажмите кнопку ниже, чтобы открыть кабинет мастера."
                else "Привет! Нажмите кнопку ниже, чтобы открыть кабинет мастера Qleex."
                t to "Открыть кабинет"
            }
        }
        if (miniAppUrl.isNotBlank()) {
            telegramBotClient.sendMessageWithWebAppButton(chatId, text, buttonText, miniAppUrl)
            try {
                telegramBotClient.setChatMenuButton(chatId, miniAppUrl, buttonText)
            } catch (ex: Exception) {
                log.warn("setChatMenuButton failed for chatId={}: {}", chatId, ex.message)
            }
        } else {
            telegramBotClient.sendMessage(chatId, text)
        }
    }

    private fun handleLinkToken(token: String, chatId: Long, telegramUserId: Long) {
        // Capture once — iter-7 review LOW-1. Two separate clock reads
        // (expiry check + usedAt stamp) were consistent in practice but
        // violated the project's Clock-injection discipline; a token at
        // the very edge of TTL could theoretically pass the first read
        // and be stamped after expiry on the second.
        val now = Instant.now(clock)
        val linkToken = telegramLinkTokenRepository
            .findByTokenAndUsedAtIsNullAndExpiresAtAfter(token, now)

        if (linkToken == null) {
            telegramBotClient.sendMessage(chatId, "Ссылка недействительна или истекла. Запросите новую в приложении.")
            return
        }

        val user = linkToken.user
        linkChatId(user, chatId)

        linkToken.usedAt = now
        telegramLinkTokenRepository.save(linkToken)

        // Stage 4 — also create the verified TELEGRAM UserAuthIdentity so the
        // connected-accounts surface lists Telegram. Service handles idempotency
        // and the "sub bound to another user" race. The chat-id binding above
        // is the legacy notification-routing path; this new call is for the
        // identity-management surface.
        identityManagementService?.confirmTelegramLink(user, telegramUserId)

        telegramBotClient.sendMessage(chatId, "Telegram успешно привязан! Теперь вы будете получать уведомления о записях.")
    }
}
