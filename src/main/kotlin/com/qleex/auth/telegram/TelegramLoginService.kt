package com.qleex.auth.telegram

import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.TelegramLoginIntentResponseDto
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.audit.AuditService
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.bot.TelegramBotClient
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class TelegramLoginService(
    private val telegramLoginSessionRepository: TelegramLoginSessionRepository,
    private val otpCodeService: OtpCodeService,
    private val telegramBotClient: TelegramBotClient,
    private val authService: AuthService,
    private val auditService: AuditService,
    private val userRepository: UserRepository,
    @Value("\${app.auth.telegram-login.session-ttl-seconds}") private val sessionTtlSeconds: Long,
    @Value("\${app.telegram.bot-username}") private val botUsername: String,
) {
    @Transactional
    fun createIntent(context: AccountContext = AccountContext.CLIENT): TelegramLoginIntentResponseDto {
        val sessionToken = UUID.randomUUID().toString().replace("-", "")
        val session = TelegramLoginSession(
            sessionToken = sessionToken,
            status = TelegramLoginStatus.PENDING,
            botContext = context,
            expiresAt = Instant.now().plusSeconds(sessionTtlSeconds),
        )
        telegramLoginSessionRepository.save(session)
        auditService.log(action = "TELEGRAM_LOGIN_INTENT_CREATED", entityType = "AUTH")

        return TelegramLoginIntentResponseDto(
            sessionToken = sessionToken,
            deepLink = "https://t.me/$botUsername?start=login_$sessionToken",
            expiresInSeconds = sessionTtlSeconds,
        )
    }

    @Transactional
    fun handleBotCallback(sessionToken: String, chatId: Long, telegramUserId: Long) {
        val session = telegramLoginSessionRepository.findBySessionTokenAndStatusNotAndExpiresAtAfter(
            sessionToken, TelegramLoginStatus.EXPIRED, Instant.now(),
        ) ?: run {
            telegramBotClient.sendMessage(chatId, "❌ Сессия не найдена или истекла.")
            return
        }

        session.telegramUserId = telegramUserId
        session.telegramChatId = chatId

        val code = otpCodeService.generate(sessionToken, OtpType.TELEGRAM_LOGIN)
        telegramBotClient.sendMessage(chatId, "\uD83D\uDD10 Код для входа в Qleex: $code\n\nВведите этот код на сайте.")

        session.status = TelegramLoginStatus.CODE_SENT
        telegramLoginSessionRepository.save(session)
    }

    @Transactional
    fun verify(dto: TelegramLoginVerifyDto): TokenResponseDto {
        val session = telegramLoginSessionRepository.findBySessionToken(dto.sessionToken)
            ?: throw BadCredentialsException("Session not found")

        if (session.expiresAt.isBefore(Instant.now())) {
            throw BadCredentialsException("Session expired")
        }

        if (session.status != TelegramLoginStatus.CODE_SENT) {
            throw BadCredentialsException("Invalid session state")
        }

        if (!otpCodeService.verify(dto.sessionToken, OtpType.TELEGRAM_LOGIN, dto.code)) {
            throw BadCredentialsException("Invalid OTP code")
        }

        val telegramUserId = session.telegramUserId
            ?: throw BadCredentialsException("Telegram user not linked to session")

        val context = session.botContext
        val (user, isNewUser) = authService.findOrCreateUser(AuthProvider.TELEGRAM, telegramUserId.toString(), context)

        // Link telegram chat ID
        if (user.telegramClientChatId == null && session.telegramChatId != null) {
            user.telegramClientChatId = session.telegramChatId  // TODO Part2: → telegramMasterChatId based on context
            userRepository.save(user)
        }

        session.status = TelegramLoginStatus.VERIFIED
        telegramLoginSessionRepository.save(session)
        auditService.log(action = "TELEGRAM_LOGIN_VERIFIED", actorId = user.id, entityType = "AUTH")

        return authService.generateTokens(user, dto.deviceId, isNewUser)
    }
}
