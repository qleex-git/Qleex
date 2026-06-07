package com.qleex.bot

import com.qleex.auth.IdentifierMasker
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.bot.dto.TelegramContact
import com.qleex.bot.dto.TelegramUpdate
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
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
    /**
     * Audit sink for the phone-binding capability grant. Nullable + defaulted-last
     * so existing wiring/tests keep compiling; production passes the bean.
     */
    private val auditService: com.qleex.audit.AuditService? = null,
) {
    companion object {
        // login_ tokens: UUID.randomUUID().toString().replace("-", "") = 32 lowercase hex chars.
        // Intentionally lowercase-only — generation always produces lowercase.
        private val LOGIN_TOKEN_REGEX = Regex("^[0-9a-f]{32}$")

        // link_ tokens: safe charset, reasonable length
        private val LINK_TOKEN_REGEX = Regex("^[A-Za-z0-9_-]{1,100}$")

        // A blocked account must not gain or confirm credentials through the bot.
        // PENDING_DELETION is included here (unlike AuthService, which excludes it so
        // the login flow can offer account-restore): the bot has NO restore flow, so
        // letting a deletion-pending user bind/verify a phone or confirm a link would
        // just write a credential to a row the ProfileDeletionFinalizer is about to reap.
        private val BLOCKED_STATUSES = setOf(
            UserStatus.SUSPENDED,
            UserStatus.BANNED,
            UserStatus.PENDING_DELETION,
            UserStatus.DELETED,
        )
    }

    private val log = LoggerFactory.getLogger(TelegramUpdateHandler::class.java)

    @Transactional
    fun handle(update: TelegramUpdate) {
        val message = update.message ?: return
        val chatId = message.chat.id
        val telegramUserId = message.from?.id ?: return

        // Phone-share (request_contact button) — the message carries a `contact`,
        // not text. Handle before the text check (text is null for contact messages).
        val contact = message.contact
        if (contact != null) {
            handleSharedContact(contact, chatId, telegramUserId)
            return
        }

        val text = message.text?.trim() ?: return

        // /start is the deep-link entry point (login_, link_ params). /app + /help
        // are convenience commands. Anything else is intentionally ignored.
        when {
            text.startsWith("/start") -> handleStart(text, chatId, telegramUserId)
            isCommand(text, "/app") -> sendAppButton(chatId)
            isCommand(text, "/help") -> sendHelp(chatId)
        }
    }

    // Exact command match — also accepts the group-chat `/cmd@BotName` and
    // `/cmd <args>` forms, but NOT a longer command like `/apple` / `/helpdesk`.
    private fun isCommand(text: String, cmd: String): Boolean =
        text == cmd || text.startsWith("$cmd ") || text.startsWith("$cmd@")

    /**
     * Defer a Telegram HTTP send until AFTER the surrounding @Transactional
     * commits, so a pooled DB connection is never held while a (possibly slow,
     * retrying — up to 30s × 3) Telegram API call runs. When no transaction is
     * active (e.g. plain unit tests, or the NOT_SUPPORTED command-registration
     * path) the block runs immediately, preserving existing semantics.
     *
     * Trade-off (intended): DB writes are durable even if the reply send later
     * fails — e.g. a chat-link or phone-bind persists and the user simply
     * doesn't get the confirmation message, instead of losing the write to a
     * rollback triggered by a transient Telegram outage.
     */
    private fun afterCommit(block: () -> Unit) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() = block()
                },
            )
        } else {
            block()
        }
    }

    /**
     * Registers the bot's "/" command menu. Called once on poller startup
     * (idempotent — Telegram replaces the whole set each call). NOT_SUPPORTED:
     * this is a pure HTTP call, so it must not hold a DB connection from the
     * class-level @Transactional.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    fun registerBotCommands() {
        val openLabel = if (botContext == BotContext.MASTER) "Открыть кабинет мастера" else "Открыть приложение Qleex"
        telegramBotClient.setMyCommands(
            listOf(
                "start" to "Главное меню",
                "app" to openLabel,
                "help" to "Помощь и возможности",
            ),
        )
    }

    private fun sendAppButton(chatId: Long) {
        val buttonText = if (botContext == BotContext.MASTER) "Открыть кабинет" else "Открыть Qleex"
        if (miniAppUrl.isNotBlank()) {
            afterCommit { telegramBotClient.sendMessageWithWebAppButton(chatId, "Откройте приложение:", buttonText, miniAppUrl) }
        } else {
            afterCommit { telegramBotClient.sendMessage(chatId, "Приложение временно недоступно.") }
        }
    }

    private fun sendHelp(chatId: Long) {
        val app = if (botContext == BotContext.MASTER) "кабинет мастера" else "приложение Qleex"
        afterCommit {
            telegramBotClient.sendMessage(
                chatId,
                "<b>Qleex — помощь</b>\n\n" +
                    "• <b>Открыть $app</b> (кнопка ниже или /app) — записи, профиль, расписание и настройки " +
                    "уведомлений находятся там.\n" +
                    "• <b>📱 Поделиться номером</b> — подтвердить телефон, чтобы получать уведомления о записях.\n" +
                    "• /start — главное меню в любой момент.",
            )
        }
        sendAppButton(chatId)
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
                afterCommit { telegramBotClient.sendMessage(chatId, "Вход через Telegram временно недоступен") }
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
            promptPhoneShareIfNeeded(identity.user, chatId)
        } else {
            sendWelcome(chatId, returning = false)
        }
    }

    /**
     * After a returning user opens the bot, nudge them to confirm their phone via
     * the "share number" button — but only once (skip if already verified).
     */
    private fun promptPhoneShareIfNeeded(user: User, chatId: Long) {
        if (user.telegramPhoneVerifiedAt != null) return
        afterCommit {
            telegramBotClient.sendMessageWithContactButton(
                chatId,
                "Чтобы подтвердить номер телефона и получать уведомления о записях, поделитесь своим номером:",
                "📱 Поделиться номером",
            )
        }
    }

    /**
     * Handles the phone number shared via the `request_contact` keyboard button.
     *
     * Security: accept ONLY the sender's own contact (`contact.user_id == from.id`
     * — Telegram populates `user_id` only for a self-shared, Telegram-verified
     * phone; a forwarded/manual contact has none, so it is rejected).
     *
     * Logic:
     *  - account already has a main phone → VERIFY it matches (mismatch → error);
     *  - first contact via the bot (no phone yet) → BIND the shared phone, unless
     *    it already belongs to a different account (conflict → error).
     */
    private fun handleSharedContact(contact: TelegramContact, chatId: Long, telegramUserId: Long) {
        if (contact.userId == null || contact.userId != telegramUserId) {
            afterCommit {
                telegramBotClient.sendMessage(
                    chatId,
                    "Пожалуйста, поделитесь <b>своим</b> номером через кнопку «📱 Поделиться номером».",
                )
            }
            return
        }

        val context = botContext.toAccountContext()
        val tgIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.TELEGRAM, telegramUserId.toString(), context,
            )
        if (tgIdentity == null) {
            afterCommit {
                telegramBotClient.sendMessage(
                    chatId,
                    "Сначала войдите в Qleex через этот бот, затем поделитесь номером.",
                )
            }
            return
        }

        val user = tgIdentity.user
        val userId = requireNotNull(user.id) { "persisted user must have an id" }

        // Account-state guard: a blocked account must not gain/confirm a credential.
        if (user.status in BLOCKED_STATUSES) {
            afterCommit { telegramBotClient.sendMessage(chatId, "Ваш аккаунт временно недоступен.") }
            return
        }

        // A Telegram contact can carry any phone (incl. non-RU); normalize defensively.
        // Do NOT log the exception message — keep the raw number out of logs.
        val sharedPhone = try {
            PhoneNormalizer.normalize(contact.phoneNumber)
        } catch (e: BusinessRuleException) {
            log.debug("Unparseable shared phone from chatId={} (non-RU or invalid format)", chatId)
            afterCommit {
                telegramBotClient.sendMessage(
                    chatId,
                    "Не удалось распознать номер. Поддерживаются только номера +7 (Россия).",
                )
            }
            return
        }

        val mainPhone = userAuthIdentityRepository
            .findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)

        if (mainPhone != null) {
            // Account has a main number → this is a verification, not a binding.
            // Stored PHONE providerUserId is already canonical (created via normalize).
            if (mainPhone.providerUserId == sharedPhone) {
                markPhoneVerified(user)
                afterCommit { telegramBotClient.sendMessageRemovingKeyboard(chatId, "✅ Номер подтверждён — он совпадает с номером вашего аккаунта.") }
            } else {
                afterCommit {
                    telegramBotClient.sendMessage(
                        chatId,
                        "❌ Этот номер не совпадает с номером вашего аккаунта Qleex. " +
                            "Поделитесь номером, привязанным к аккаунту.",
                    )
                }
            }
            return
        }

        // Staff never accumulate non-email credentials (staff-no-magic-link /
        // phone-otp-client-master-only invariants). Block the BIND path that would
        // create a PHONE identity; the VERIFY path above stays allowed (no new credential).
        if (user.role.isStaff) {
            auditService?.log(
                action = "STAFF_PHONE_BIND_BLOCKED",
                actorId = userId,
                entityType = "AUTH",
                metadata = """{"role":"${user.role.name}","context":"${context.name}"}""",
            )
            afterCommit { telegramBotClient.sendMessage(chatId, "Это действие недоступно для данного аккаунта.") }
            return
        }

        // No main number yet (first contact via bot) → bind the Telegram-verified
        // phone. Check ownership ACROSS contexts (the unique key is
        // (provider, provider_user_id, account_context), so the same number can be a
        // CLIENT identity of user A AND a MASTER identity of user B — the single-result
        // finder would be nondeterministic). Conflict only if some OTHER user owns it.
        val owners = userAuthIdentityRepository
            .findAllByProviderAndProviderUserId(AuthProvider.PHONE, sharedPhone)
        if (owners.any { it.user.id != userId }) {
            afterCommit { telegramBotClient.sendMessageRemovingKeyboard(chatId, "❌ Этот номер уже привязан к другому аккаунту Qleex.") }
            return
        }
        if (owners.none { it.user.id == userId && it.accountContext == context }) {
            try {
                userAuthIdentityRepository.save(
                    UserAuthIdentity(
                        user = user,
                        provider = AuthProvider.PHONE,
                        providerUserId = sharedPhone,
                        verified = true,
                        accountContext = context,
                    ),
                )
            } catch (e: DataIntegrityViolationException) {
                // Concurrent bind for the same (phone, context) won the unique-key
                // race between our ownership read and this save. Don't leave the
                // user without a reply — ask them to retry (a re-share is
                // self-healing: the row now exists, so the next attempt verifies it).
                log.debug("Phone-bind unique-key race for userId={} context={}", userId, botContext, e)
                // Immediate (NOT afterCommit): the constraint violation marks the
                // tx rollback-only, so an afterCommit callback would never fire.
                telegramBotClient.sendMessageRemovingKeyboard(chatId, "Не удалось привязать номер — попробуйте ещё раз.")
                return
            }
            // Binding a verified PHONE identity grants phone-OTP login capability —
            // audit it like any other auth-method addition (dispute trail + alerts).
            auditService?.log(
                action = "TELEGRAM_PHONE_BOUND",
                actorId = userId,
                entityType = "AUTH",
                entityId = IdentifierMasker.mask(sharedPhone),
                metadata = """{"context":"${context.name}"}""",
            )
            log.info("Bound Telegram-shared phone to userId={} context={}", user.id, botContext)
        }
        markPhoneVerified(user)
        afterCommit { telegramBotClient.sendMessageRemovingKeyboard(chatId, "✅ Номер телефона привязан к вашему аккаунту.") }
    }

    private fun markPhoneVerified(user: User) {
        // Stamp once — re-shares (already-verified) are a no-op DB-wise.
        if (user.telegramPhoneVerifiedAt != null) return
        user.telegramPhoneVerifiedAt = Instant.now(clock)
        userRepository.save(user)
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
            afterCommit {
                telegramBotClient.sendMessageWithWebAppButton(chatId, text, buttonText, miniAppUrl)
                try {
                    telegramBotClient.setChatMenuButton(chatId, miniAppUrl, buttonText)
                } catch (ex: Exception) {
                    log.warn("setChatMenuButton failed for chatId={}: {}", chatId, ex.message)
                }
            }
        } else {
            afterCommit { telegramBotClient.sendMessage(chatId, text) }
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
            afterCommit { telegramBotClient.sendMessage(chatId, "Ссылка недействительна или истекла. Запросите новую в приложении.") }
            return
        }

        val user = linkToken.user
        // Account-state guard — a blocked account must not link/confirm via the bot.
        // Leave the token unconsumed (it expires by TTL); a re-activated user can retry.
        if (user.status in BLOCKED_STATUSES) {
            afterCommit { telegramBotClient.sendMessage(chatId, "Ваш аккаунт временно недоступен.") }
            return
        }
        linkChatId(user, chatId)

        linkToken.usedAt = now
        telegramLinkTokenRepository.save(linkToken)

        // Stage 4 — also create the verified TELEGRAM UserAuthIdentity so the
        // connected-accounts surface lists Telegram. Service handles idempotency
        // and the "sub bound to another user" race. The chat-id binding above
        // is the legacy notification-routing path; this new call is for the
        // identity-management surface.
        identityManagementService?.confirmTelegramLink(user, telegramUserId)

        afterCommit { telegramBotClient.sendMessage(chatId, "Telegram успешно привязан! Теперь вы будете получать уведомления о записях.") }
    }
}
