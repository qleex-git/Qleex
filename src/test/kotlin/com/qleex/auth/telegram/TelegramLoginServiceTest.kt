package com.qleex.auth.telegram

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.bot.TelegramBotClient
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.security.authentication.BadCredentialsException
import java.time.Instant

@ExtendWith(MockitoExtension::class)
class TelegramLoginServiceTest {

    @Mock lateinit var telegramLoginSessionRepository: TelegramLoginSessionRepository
    @Mock lateinit var otpCodeService: OtpCodeService
    @Mock lateinit var telegramBotClient: TelegramBotClient
    @Mock lateinit var authService: AuthService
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var userRepository: UserRepository

    private lateinit var telegramLoginService: TelegramLoginService

    @BeforeEach
    fun setUp() {
        telegramLoginService = TelegramLoginService(
            telegramLoginSessionRepository = telegramLoginSessionRepository,
            otpCodeService = otpCodeService,
            telegramBotClient = telegramBotClient,
            authService = authService,
            auditService = auditService,
            userRepository = userRepository,
            sessionTtlSeconds = 600,
            botUsername = "QleeTestBot",
        )
    }

    @Test
    fun `createIntent creates session and returns deep link`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        val result = telegramLoginService.createIntent()

        assertNotNull(result.sessionToken)
        assertTrue(result.deepLink.startsWith("https://t.me/QleeTestBot?start=login_"))
        assertEquals(600, result.expiresInSeconds)

        verify(telegramLoginSessionRepository).save(any<TelegramLoginSession>())
    }

    @Test
    fun `handleBotCallback fills telegramUserId and sends OTP`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.PENDING,
            expiresAt = Instant.now().plusSeconds(600),
        )

        whenever(
            telegramLoginSessionRepository.findBySessionTokenAndStatusNotAndExpiresAtAfter(
                eq("test-session-token"), eq(TelegramLoginStatus.EXPIRED), any()
            )
        ).thenReturn(session)
        whenever(otpCodeService.generate("test-session-token", OtpType.TELEGRAM_LOGIN)).thenReturn("123456")
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        telegramLoginService.handleBotCallback("test-session-token", 99999L, 12345L)

        assertEquals(12345L, session.telegramUserId)
        assertEquals(99999L, session.telegramChatId)
        assertEquals(TelegramLoginStatus.CODE_SENT, session.status)
        verify(telegramBotClient).sendMessage(eq(99999L), argThat { this.contains("123456") })
    }

    @Test
    fun `verify with correct code returns tokens`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = AccountContext.CLIENT,
            expiresAt = Instant.now().plusSeconds(600),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 99999L
        }

        val user = testUser()
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = false)

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)
        whenever(otpCodeService.verify("test-session-token", OtpType.TELEGRAM_LOGIN, "123456")).thenReturn(true)
        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(false))).thenReturn(tokens)
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")
        val result = telegramLoginService.verify(dto)

        assertEquals("access", result.accessToken)
        assertEquals(TelegramLoginStatus.VERIFIED, session.status)
    }

    @Test
    fun `verify with expired session throws`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.CODE_SENT,
            expiresAt = Instant.now().minusSeconds(60),
        )

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")

        assertThrows(BadCredentialsException::class.java) {
            telegramLoginService.verify(dto)
        }
    }

    @Test
    fun `verify when status is not CODE_SENT throws`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.PENDING,
            expiresAt = Instant.now().plusSeconds(600),
        )

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")

        assertThrows(BadCredentialsException::class.java) {
            telegramLoginService.verify(dto)
        }
    }

    // --- I25-A1: bot_context ---

    @Test
    fun `verify reads context from session botContext`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = AccountContext.MASTER,
            expiresAt = Instant.now().plusSeconds(600),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 99999L
        }

        val user = testUser(role = com.qleex.users.enums.Role.MASTER, accountContext = AccountContext.MASTER)
        val tokens = TokenResponseDto(accessToken = "master-access", refreshToken = "master-refresh", isNewUser = true)

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)
        whenever(otpCodeService.verify("test-session-token", OtpType.TELEGRAM_LOGIN, "123456")).thenReturn(true)
        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.MASTER)).thenReturn(Pair(user, true))
        whenever(authService.generateTokens(eq(user), isNull(), eq(true))).thenReturn(tokens)
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")
        val result = telegramLoginService.verify(dto)

        assertEquals("master-access", result.accessToken)
        // Verify context came from session.botContext, not from a parameter
        verify(authService).findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.MASTER)
    }

    @Test
    fun `createIntent MASTER saves botContext MASTER on session`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        telegramLoginService.createIntent(AccountContext.MASTER)

        verify(telegramLoginSessionRepository).save(argThat<TelegramLoginSession> {
            botContext == AccountContext.MASTER
        })
    }

    @Test
    fun `createIntent default saves botContext CLIENT on session`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        telegramLoginService.createIntent()

        verify(telegramLoginSessionRepository).save(argThat<TelegramLoginSession> {
            botContext == AccountContext.CLIENT
        })
    }
}
