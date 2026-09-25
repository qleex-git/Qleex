package com.qleex.auth.telegram

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.bot.BotContext
import com.qleex.bot.TelegramBotClient
import com.qleex.bot.TelegramBotProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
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

    @Mock lateinit var clientBotClient: TelegramBotClient

    @Mock lateinit var masterBotClient: TelegramBotClient

    @Mock lateinit var authService: AuthService

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var userRepository: UserRepository

    private lateinit var telegramLoginService: TelegramLoginService

    private val props = TelegramBotProperties(
        clientBot = TelegramBotProperties.BotConfig(token = "client-token", username = "QleeTestBot"),
        masterBot = TelegramBotProperties.BotConfig(token = "master-token", username = "QleeTestProBot"),
    )

    @BeforeEach
    fun setUp() {
        telegramLoginService = TelegramLoginService(
            telegramLoginSessionRepository = telegramLoginSessionRepository,
            otpCodeService = otpCodeService,
            props = props,
            clientBotClient = clientBotClient,
            masterBotClient = masterBotClient,
            authService = authService,
            auditService = auditService,
            userRepository = userRepository,
            clock = java.time.Clock.systemUTC(),
            sessionTtlSeconds = 600,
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
            botContext = BotContext.CLIENT,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        )

        whenever(
            telegramLoginSessionRepository.findBySessionTokenAndStatusInAndExpiresAtAfter(
                eq("test-session-token"), eq(TelegramLoginService.RESENDABLE_STATUSES), any()
            )
        ).thenReturn(session)
        whenever(otpCodeService.generate("test-session-token", OtpType.TELEGRAM_LOGIN))
            .thenReturn(com.qleex.auth.otp.OtpIssue(java.util.UUID.randomUUID(), "123456", Instant.now().plusSeconds(300)))
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(clientBotClient.isConfigured).thenReturn(true)
        whenever(clientBotClient.sendMessage(any(), any())).thenReturn(true)

        telegramLoginService.handleBotCallback("test-session-token", 99999L, 12345L)

        assertEquals(12345L, session.telegramUserId)
        assertEquals(99999L, session.telegramChatId)
        assertEquals(TelegramLoginStatus.CODE_SENT, session.status)
        verify(clientBotClient).sendMessage(eq(99999L), argThat { this.contains("123456") })
    }

    @Test
    fun `handleBotCallback never re-opens a consumed session`() {
        // A VERIFIED/EXPIRED session is not in RESENDABLE_STATUSES → the lookup misses.
        assertFalse(TelegramLoginStatus.VERIFIED in TelegramLoginService.RESENDABLE_STATUSES)
        assertFalse(TelegramLoginStatus.EXPIRED in TelegramLoginService.RESENDABLE_STATUSES)
        whenever(
            telegramLoginSessionRepository.findBySessionTokenAndStatusInAndExpiresAtAfter(
                eq("used-token"), eq(TelegramLoginService.RESENDABLE_STATUSES), any()
            )
        ).thenReturn(null)

        telegramLoginService.handleBotCallback("used-token", 99999L, 12345L)

        verify(otpCodeService, never()).generate(any(), any())
        verify(telegramLoginSessionRepository, never()).save(any<TelegramLoginSession>())
    }

    @Test
    fun `handleBotCallback rolls the code back and keeps the session PENDING when Telegram send fails`() {
        val session = TelegramLoginSession(
            sessionToken = "flaky-token",
            status = TelegramLoginStatus.PENDING,
            botContext = BotContext.CLIENT,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        )
        val otpId = java.util.UUID.randomUUID()
        whenever(
            telegramLoginSessionRepository.findBySessionTokenAndStatusInAndExpiresAtAfter(
                eq("flaky-token"), eq(TelegramLoginService.RESENDABLE_STATUSES), any()
            )
        ).thenReturn(session)
        whenever(otpCodeService.generate("flaky-token", OtpType.TELEGRAM_LOGIN))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId, "111222", Instant.now().plusSeconds(300)))
        whenever(clientBotClient.isConfigured).thenReturn(true)
        whenever(clientBotClient.sendMessage(any(), any())).thenReturn(false)

        telegramLoginService.handleBotCallback("flaky-token", 99999L, 12345L)

        verify(otpCodeService).discard(otpId)
        assertEquals(TelegramLoginStatus.PENDING, session.status)
        verify(telegramLoginSessionRepository, never()).save(any<TelegramLoginSession>())
    }

    @Test
    fun `verify with correct code returns tokens`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = BotContext.CLIENT,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 99999L
        }

        val user = testUser()
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = false)

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)
        whenever(otpCodeService.verify("test-session-token", OtpType.TELEGRAM_LOGIN, "123456")).thenReturn(true)
        whenever(authService.findOrCreateUserWithLegalGate(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)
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
            createdAt = Instant.now(),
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
            createdAt = Instant.now(),
        )

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")

        assertThrows(BadCredentialsException::class.java) {
            telegramLoginService.verify(dto)
        }
    }

    // --- I25 Part 1: bot_context ---

    @Test
    fun `verify reads context from session botContext`() {
        val session = TelegramLoginSession(
            sessionToken = "test-session-token",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = BotContext.MASTER,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 99999L
        }

        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val tokens = TokenResponseDto(accessToken = "master-access", refreshToken = "master-refresh", isNewUser = true)

        whenever(telegramLoginSessionRepository.findBySessionToken("test-session-token")).thenReturn(session)
        whenever(otpCodeService.verify("test-session-token", OtpType.TELEGRAM_LOGIN, "123456")).thenReturn(true)
        whenever(authService.findOrCreateUserWithLegalGate(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.MASTER), anyOrNull())).thenReturn(Pair(user, true))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(true))).thenReturn(tokens)
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = TelegramLoginVerifyDto(sessionToken = "test-session-token", code = "123456")
        val result = telegramLoginService.verify(dto)

        assertEquals("master-access", result.accessToken)
        verify(authService).findOrCreateUserWithLegalGate(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.MASTER), anyOrNull())
    }

    @Test
    fun `createIntent MASTER saves botContext MASTER on session`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        telegramLoginService.createIntent(AccountContext.MASTER)

        verify(telegramLoginSessionRepository).save(argThat<TelegramLoginSession> {
            botContext == BotContext.MASTER
        })
    }

    @Test
    fun `createIntent default saves botContext CLIENT on session`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        telegramLoginService.createIntent()

        verify(telegramLoginSessionRepository).save(argThat<TelegramLoginSession> {
            botContext == BotContext.CLIENT
        })
    }

    // --- I25 Part 2: dual bot ---

    @Test
    fun `createIntent MASTER uses master bot username in deep-link`() {
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }

        val result = telegramLoginService.createIntent(AccountContext.MASTER)

        assertTrue(result.deepLink.startsWith("https://t.me/QleeTestProBot?start=login_"))
    }

    @Test
    fun `createIntent MASTER throws if master bot not configured`() {
        val propsNoMaster = TelegramBotProperties(
            clientBot = TelegramBotProperties.BotConfig(token = "client-token", username = "QleeTestBot"),
            masterBot = TelegramBotProperties.BotConfig(token = "", username = "QleeTestProBot"),
        )
        val service = TelegramLoginService(
            telegramLoginSessionRepository = telegramLoginSessionRepository,
            otpCodeService = otpCodeService,
            props = propsNoMaster,
            clientBotClient = clientBotClient,
            masterBotClient = masterBotClient,
            authService = authService,
            auditService = auditService,
            userRepository = userRepository,
            clock = java.time.Clock.systemUTC(),
            sessionTtlSeconds = 600,
        )

        assertThrows(BusinessRuleException::class.java) {
            service.createIntent(AccountContext.MASTER)
        }
    }

    @Test
    fun `handleBotCallback sends OTP via bot matching session botContext`() {
        val session = TelegramLoginSession(
            sessionToken = "master-session",
            status = TelegramLoginStatus.PENDING,
            botContext = BotContext.MASTER,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        )

        whenever(
            telegramLoginSessionRepository.findBySessionTokenAndStatusInAndExpiresAtAfter(
                eq("master-session"), eq(TelegramLoginService.RESENDABLE_STATUSES), any()
            )
        ).thenReturn(session)
        whenever(otpCodeService.generate("master-session", OtpType.TELEGRAM_LOGIN))
            .thenReturn(com.qleex.auth.otp.OtpIssue(java.util.UUID.randomUUID(), "654321", Instant.now().plusSeconds(300)))
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(masterBotClient.isConfigured).thenReturn(true)
        whenever(masterBotClient.sendMessage(any(), any())).thenReturn(true)

        telegramLoginService.handleBotCallback("master-session", 88888L, 77777L)

        verify(masterBotClient).sendMessage(eq(88888L), argThat { contains("654321") })
        verify(clientBotClient, never()).sendMessage(any(), any())
    }

    @Test
    fun `verify MASTER links telegramMasterChatId`() {
        val session = TelegramLoginSession(
            sessionToken = "master-session",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = BotContext.MASTER,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 88888L
        }

        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = true)

        whenever(telegramLoginSessionRepository.findBySessionToken("master-session")).thenReturn(session)
        whenever(otpCodeService.verify("master-session", OtpType.TELEGRAM_LOGIN, "654321")).thenReturn(true)
        whenever(authService.findOrCreateUserWithLegalGate(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.MASTER), anyOrNull())).thenReturn(Pair(user, true))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(true))).thenReturn(tokens)
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = TelegramLoginVerifyDto(sessionToken = "master-session", code = "654321")
        telegramLoginService.verify(dto)

        assertEquals(88888L, user.telegramMasterChatId)
        assertNull(user.telegramClientChatId)
    }

    @Test
    fun `verify CLIENT links telegramClientChatId`() {
        val session = TelegramLoginSession(
            sessionToken = "client-session",
            status = TelegramLoginStatus.CODE_SENT,
            botContext = BotContext.CLIENT,
            expiresAt = Instant.now().plusSeconds(600),
            createdAt = Instant.now(),
        ).apply {
            telegramUserId = 12345L
            telegramChatId = 77777L
        }

        val user = testUser()
        val tokens = TokenResponseDto(accessToken = "access", refreshToken = "refresh", isNewUser = false)

        whenever(telegramLoginSessionRepository.findBySessionToken("client-session")).thenReturn(session)
        whenever(otpCodeService.verify("client-session", OtpType.TELEGRAM_LOGIN, "111111")).thenReturn(true)
        whenever(authService.findOrCreateUserWithLegalGate(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)
        whenever(telegramLoginSessionRepository.save(any<TelegramLoginSession>())).thenAnswer { it.arguments[0] }
        whenever(userRepository.save(any())).thenAnswer { it.arguments[0] }

        val dto = TelegramLoginVerifyDto(sessionToken = "client-session", code = "111111")
        telegramLoginService.verify(dto)

        assertEquals(77777L, user.telegramClientChatId)
        assertNull(user.telegramMasterChatId)
    }
}
