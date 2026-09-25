package com.qleex.auth.telegram

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.TelegramLoginIntentResponseDto
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.otp.issueAndDeliver
import com.qleex.auth.sender.SenderException
import com.qleex.bot.BotContext
import com.qleex.bot.TelegramBotClient
import com.qleex.bot.TelegramBotProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class TelegramLoginService(
    private val telegramLoginSessionRepository: TelegramLoginSessionRepository,
    private val otpCodeService: OtpCodeService,
    private val props: TelegramBotProperties,
    @Qualifier("clientBotClient") private val clientBotClient: TelegramBotClient,
    @Qualifier("masterBotClient") private val masterBotClient: TelegramBotClient,
    private val authService: AuthService,
    private val auditService: AuditService,
    private val userRepository: UserRepository,
    private val clock: Clock,
    @Value("\${app.auth.telegram-login.session-ttl-seconds}") private val sessionTtlSeconds: Long,
) {
    private val log = LoggerFactory.getLogger(TelegramLoginService::class.java)

    @Transactional
    fun createIntent(context: AccountContext = AccountContext.CLIENT): TelegramLoginIntentResponseDto {
        val botCtx = BotContext.fromAccountContext(context)
        val botConfig = props.configFor(botCtx)

        if (!botConfig.isConfigured) {
            throw BusinessRuleException("Telegram-бот для контекста ${botCtx.name} не настроен")
        }

        val sessionToken = UUID.randomUUID().toString().replace("-", "")
        val session = TelegramLoginSession(
            sessionToken = sessionToken,
            status = TelegramLoginStatus.PENDING,
            botContext = botCtx,
            expiresAt = Instant.now(clock).plusSeconds(sessionTtlSeconds),
            createdAt = Instant.now(clock),
        )
        telegramLoginSessionRepository.save(session)
        auditService.log(action = "TELEGRAM_LOGIN_INTENT_CREATED", entityType = "AUTH")

        return TelegramLoginIntentResponseDto(
            sessionToken = sessionToken,
            deepLink = "https://t.me/${botConfig.username}?start=login_$sessionToken",
            expiresInSeconds = sessionTtlSeconds,
        )
    }

    @Transactional
    fun handleBotCallback(sessionToken: String, chatId: Long, telegramUserId: Long) {
        // Only a session still waiting for its code may be (re)sent one. VERIFIED is
        // excluded: re-opening the deep link (or Telegram redelivering the same
        // `/start` — updates are at-least-once) used to reset a consumed session to
        // CODE_SENT, so one single-use link could mint another token pair.
        val session = telegramLoginSessionRepository.findBySessionTokenAndStatusInAndExpiresAtAfter(
            sessionToken, RESENDABLE_STATUSES, Instant.now(clock),
        ) ?: run {
            clientBotClient.sendMessage(chatId, "Сессия не найдена или истекла.")
            return
        }

        val botClient = botClientFor(session.botContext)
        if (!botClient.isConfigured) {
            log.warn("Bot not configured for context={}, cannot send OTP", session.botContext)
            return
        }

        try {
            otpCodeService.issueAndDeliver(sessionToken, OtpType.TELEGRAM_LOGIN) { issue ->
                val sent = botClient.sendMessage(chatId, "\uD83D\uDD10 Код для входа в Qleex: ${issue.code}\n\nВведите этот код на сайте.")
                if (!sent) throw SenderException("telegram_bot", null, "Telegram sendMessage failed")
            }
        } catch (e: SenderException) {
            // The code was rolled back; the session stays PENDING so the user can
            // simply re-open the link instead of hitting the OTP cooldown.
            log.warn("Telegram login OTP not delivered for context={}: {}", session.botContext, e.message)
            return
        }

        // Mutate the managed entity only AFTER the OTP is sent — assigning before
        // the isConfigured early-return would still be flushed by Hibernate
        // dirty-checking (method is @Transactional), leaving a PENDING session with
        // telegram_user_id/chat_id (PII) persisted but no code delivered.
        session.telegramUserId = telegramUserId
        session.telegramChatId = chatId
        session.status = TelegramLoginStatus.CODE_SENT
        telegramLoginSessionRepository.save(session)
    }

    /**
     * Telegram deep-link verify.
     *
     * **Carve-out from the split-consent flow**: deeplink carries session
     * state (`telegram_login_sessions.status` + chat-ID linkage). The
     * pending-token mechanism (AuthService.findOrCreateUserOrPending +
     * /registration/complete) does NOT yet coordinate with this session
     * state machine — wiring it would require either a JSONB
     * `provider_metadata` column on `registration_pending_tokens` carrying
     * sessionToken + chatId, or a side-table that the completion endpoint
     * looks up after user creation. Both are non-trivial.
     *
     * Until PR-1b adds that coordination, deeplink verify continues to use
     * the legacy strict path (`findOrCreateUserWithLegalGate` throws if
     * `legalContext` is null). The frontend will keep bundling
     * `registrationData` for the deeplink flow specifically.
     *
     * The other 5 verify entry points (phone-OTP, email-OTP, telegram-init,
     * google-OAuth, apple-OAuth) DO support the pending flow.
     */
    @Transactional
    fun verify(
        dto: TelegramLoginVerifyDto,
        legalContext: com.qleex.legal.LegalRegistrationContext? = null,
    ): com.qleex.auth.dto.AuthVerifyResponseDto {
        val session = telegramLoginSessionRepository.findBySessionToken(dto.sessionToken)
            ?: throw BadCredentialsException("Authentication failed")

        if (session.expiresAt.isBefore(Instant.now(clock))) {
            throw BadCredentialsException("Authentication failed")
        }

        if (session.status != TelegramLoginStatus.CODE_SENT) {
            throw BadCredentialsException("Authentication failed")
        }

        if (!otpCodeService.verify(dto.sessionToken, OtpType.TELEGRAM_LOGIN, dto.code)) {
            // Emit the same brute-force signal as the other OTP paths
            // (AuthService.verifyOtpAndIssueTokens) so SIEM alerts on
            // OTP_VERIFY_FAILED cover the Telegram deep-link flow too.
            auditService.log(
                action = "OTP_VERIFY_FAILED",
                entityType = "AUTH",
                metadata = """{"type":"TELEGRAM_LOGIN"}""",
            )
            throw BadCredentialsException("Invalid OTP code")
        }

        val telegramUserId = session.telegramUserId
            ?: throw BadCredentialsException("Authentication failed")

        val context = session.botContext.toAccountContext()
        val (user, isNewUser) = authService.findOrCreateUserWithLegalGate(
            AuthProvider.TELEGRAM, telegramUserId.toString(), context, legalContext,
        )
        if (user.status in com.qleex.auth.AuthService.BLOCKED_STATUSES) throw BadCredentialsException("Authentication failed")

        // Link chat ID by bot context
        if (session.telegramChatId != null) {
            when (session.botContext) {
                BotContext.CLIENT -> {
                    if (user.telegramClientChatId == null) {
                        user.telegramClientChatId = session.telegramChatId
                        userRepository.save(user)
                    }
                }
                BotContext.MASTER -> {
                    if (user.telegramMasterChatId == null) {
                        user.telegramMasterChatId = session.telegramChatId
                        userRepository.save(user)
                    }
                }
            }
        }

        session.status = TelegramLoginStatus.VERIFIED
        telegramLoginSessionRepository.save(session)
        auditService.log(action = "TELEGRAM_LOGIN_VERIFIED", actorId = user.id, entityType = "AUTH")

        val tokens = authService.generateTokens(user, dto.deviceId, com.qleex.users.enums.AuthProvider.TELEGRAM, isNewUser)
        val next = if (isNewUser) {
            com.qleex.auth.dto.AuthVerifyResponseDto.NEXT_NAME
        } else {
            com.qleex.auth.dto.AuthVerifyResponseDto.NEXT_HOME
        }
        return com.qleex.auth.dto.AuthVerifyResponseDto.authenticated(tokens, next)
    }

    private fun botClientFor(ctx: BotContext): TelegramBotClient = when (ctx) {
        BotContext.CLIENT -> clientBotClient
        BotContext.MASTER -> masterBotClient
    }

    companion object {
        /** Sessions that may still be (re)sent a code — never VERIFIED or EXPIRED. */
        val RESENDABLE_STATUSES = listOf(TelegramLoginStatus.PENDING, TelegramLoginStatus.CODE_SENT)
    }
}
