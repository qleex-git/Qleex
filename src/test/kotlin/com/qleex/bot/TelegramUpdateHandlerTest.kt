package com.qleex.bot

import com.qleex.auth.AccountContext
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.bot.dto.TelegramChat
import com.qleex.bot.dto.TelegramMessage
import com.qleex.bot.dto.TelegramUpdate
import com.qleex.bot.dto.TelegramUser
import com.qleex.testUser
import com.qleex.users.entity.TelegramLinkToken
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.TelegramLinkTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@ExtendWith(MockitoExtension::class)
class TelegramUpdateHandlerTest {

    @Mock lateinit var telegramBotClient: TelegramBotClient

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var telegramLinkTokenRepository: TelegramLinkTokenRepository

    private lateinit var handler: TelegramUpdateHandler

    private val miniAppUrl = "https://qleex.com"
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-19T12:00:00Z"), ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        handler = TelegramUpdateHandler(
            botContext = BotContext.CLIENT,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = miniAppUrl,
            telegramLoginService = null,
            clock = clock,
        )
    }

    private fun update(text: String?, chatId: Long = 12345L, userId: Long = 99999L) =
        TelegramUpdate(
            updateId = 1,
            message = TelegramMessage(
                messageId = 1,
                from = TelegramUser(id = userId),
                chat = TelegramChat(id = chatId, type = "private"),
                text = text,
            ),
        )

    // --- /start with existing Telegram user ---

    @Test
    fun `start links chatId and sends returning welcome with webapp button`() {
        val user = testUser(role = Role.CLIENT)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(identity)

        handler.handle(update("/start"))

        verify(userRepository).save(user)
        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), argThat { contains("С возвращением") }, eq("Открыть Qleex"), eq(miniAppUrl))
    }

    @Test
    fun `start with already linked chatId does not re-save`() {
        val user = testUser(role = Role.CLIENT, telegramClientChatId = 12345L)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(identity)

        handler.handle(update("/start"))

        verify(userRepository, never()).save(any())
    }

    // --- /start without existing user ---

    @Test
    fun `start for unknown user sends new welcome`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), argThat { contains("Привет") }, eq("Открыть Qleex"), eq(miniAppUrl))
    }

    // --- /start link_<token> ---

    @Test
    fun `start with valid link token links chat and confirms`() {
        val user = testUser()
        val linkToken = TelegramLinkToken(user = user, token = "abc123", expiresAt = Instant.now().plusSeconds(3600))
        whenever(telegramLinkTokenRepository.findByTokenAndUsedAtIsNullAndExpiresAtAfter(eq("abc123"), any())).thenReturn(linkToken)

        handler.handle(update("/start link_abc123"))

        verify(userRepository).save(user)
        verify(telegramLinkTokenRepository).save(linkToken)
        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("успешно привязан") })
    }

    @Test
    fun `start with expired link token sends error`() {
        whenever(telegramLinkTokenRepository.findByTokenAndUsedAtIsNullAndExpiresAtAfter(eq("expired"), any())).thenReturn(null)

        handler.handle(update("/start link_expired"))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("недействительна") })
    }

    // --- edge cases ---

    @Test
    fun `handle ignores update without message`() {
        handler.handle(TelegramUpdate(updateId = 1, message = null))

        verifyNoInteractions(telegramBotClient)
    }

    @Test
    fun `handle ignores update without text`() {
        handler.handle(update(text = null))

        verifyNoInteractions(telegramBotClient)
    }

    @Test
    fun `handle ignores non-start commands`() {
        handler.handle(update("/help"))

        verifyNoInteractions(telegramBotClient)
    }

    // --- miniAppUrl blank ---

    @Test
    fun `start sends plain message when miniAppUrl is blank`() {
        val handlerNoApp = TelegramUpdateHandler(
            botContext = BotContext.CLIENT,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "",
            telegramLoginService = null,
            clock = clock,
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handlerNoApp.handle(update("/start"))

        verify(telegramBotClient).sendMessage(eq(12345L), any())
        verify(telegramBotClient, never()).sendMessageWithWebAppButton(any(), any(), any(), any())
    }

    // --- BotContext-aware: CLIENT ---

    @Test
    fun `CLIENT bot start links telegramClientChatId`() {
        val user = testUser(role = Role.CLIENT)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(identity)

        handler.handle(update("/start"))

        assertEquals(12345L, user.telegramClientChatId)
        assertNull(user.telegramMasterChatId)
    }

    @Test
    fun `CLIENT bot NEVER writes telegramMasterChatId`() {
        val user = testUser(role = Role.CLIENT)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(identity)

        handler.handle(update("/start"))

        assertNull(user.telegramMasterChatId)
    }

    @Test
    fun `CLIENT bot welcome says Открыть Qleex`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithWebAppButton(any(), any(), eq("Открыть Qleex"), any())
    }

    // --- BotContext-aware: MASTER ---

    @Test
    fun `MASTER bot start links telegramMasterChatId`() {
        val masterHandler = TelegramUpdateHandler(
            botContext = BotContext.MASTER,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "https://master.qleex.com",
            telegramLoginService = null,
            clock = clock,
        )
        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true, accountContext = AccountContext.MASTER)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.MASTER)).thenReturn(identity)

        masterHandler.handle(update("/start"))

        assertEquals(12345L, user.telegramMasterChatId)
        assertNull(user.telegramClientChatId)
    }

    @Test
    fun `MASTER bot NEVER writes telegramClientChatId`() {
        val masterHandler = TelegramUpdateHandler(
            botContext = BotContext.MASTER,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "https://master.qleex.com",
            telegramLoginService = null,
            clock = clock,
        )
        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true, accountContext = AccountContext.MASTER)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.MASTER)).thenReturn(identity)

        masterHandler.handle(update("/start"))

        assertNull(user.telegramClientChatId)
    }

    @Test
    fun `MASTER bot welcome says Открыть кабинет`() {
        val masterHandler = TelegramUpdateHandler(
            botContext = BotContext.MASTER,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "https://master.qleex.com",
            telegramLoginService = null,
            clock = clock,
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.MASTER)).thenReturn(null)

        masterHandler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithWebAppButton(any(), any(), eq("Открыть кабинет"), any())
    }

    @Test
    fun `auto-link uses findByProviderAndProviderUserIdAndAccountContext with correct context`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handler.handle(update("/start"))

        verify(userAuthIdentityRepository).findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)
        verify(userAuthIdentityRepository, never()).findByProviderAndProviderUserId(any(), any())
    }

    // --- setChatMenuButton ---

    @Test
    fun `start calls setChatMenuButton with miniAppUrl for CLIENT bot`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handler.handle(update("/start"))

        verify(telegramBotClient).setChatMenuButton(eq(12345L), eq(miniAppUrl), eq("Открыть Qleex"))
    }

    @Test
    fun `start does NOT call setChatMenuButton when miniAppUrl is blank`() {
        val handlerNoApp = TelegramUpdateHandler(
            botContext = BotContext.CLIENT,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "",
            telegramLoginService = null,
            clock = clock,
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handlerNoApp.handle(update("/start"))

        verify(telegramBotClient, never()).setChatMenuButton(any(), any(), any())
    }

    @Test
    fun `start still sends welcome when setChatMenuButton throws`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)
        whenever(telegramBotClient.setChatMenuButton(any(), any(), any())).thenThrow(RuntimeException("API error"))

        handler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), any(), eq("Открыть Qleex"), eq(miniAppUrl))
    }

    // --- Token validation (S5) ---

    @Test
    fun `start with invalid login_ token format is silently ignored`() {
        handler.handle(update("/start login_ZZZZ"))

        verifyNoInteractions(telegramBotClient, userRepository, userAuthIdentityRepository, telegramLinkTokenRepository)
    }

    @Test
    fun `start with oversized login_ token is silently ignored`() {
        val oversized = "a".repeat(64)
        handler.handle(update("/start login_$oversized"))

        verifyNoInteractions(telegramBotClient, userRepository, userAuthIdentityRepository, telegramLinkTokenRepository)
    }

    @Test
    fun `start with empty link_ token is silently ignored`() {
        handler.handle(update("/start link_"))

        verifyNoInteractions(telegramBotClient, userRepository, userAuthIdentityRepository, telegramLinkTokenRepository)
    }

    @Test
    fun `start with link_ token containing whitespace is silently ignored`() {
        handler.handle(update("/start link_abc def"))

        verifyNoInteractions(telegramBotClient, userRepository, userAuthIdentityRepository, telegramLinkTokenRepository)
    }

    @Test
    fun `start with valid 32-char hex login_ token proceeds to login flow`() {
        val loginService = mock<TelegramLoginService>()
        val handlerWithLogin = TelegramUpdateHandler(
            botContext = BotContext.CLIENT,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = miniAppUrl,
            telegramLoginService = loginService,
            clock = clock,
        )
        val validToken = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4"

        handlerWithLogin.handle(update("/start login_$validToken"))

        verify(loginService).handleBotCallback(validToken, 12345L, 99999L)
    }

    @Test
    fun `MASTER bot link_token links telegramMasterChatId`() {
        val masterHandler = TelegramUpdateHandler(
            botContext = BotContext.MASTER,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = "https://master.qleex.com",
            telegramLoginService = null,
            clock = clock,
        )
        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val linkToken = TelegramLinkToken(user = user, token = "master-link", expiresAt = Instant.now().plusSeconds(3600))
        whenever(telegramLinkTokenRepository.findByTokenAndUsedAtIsNullAndExpiresAtAfter(eq("master-link"), any())).thenReturn(linkToken)

        masterHandler.handle(update("/start link_master-link"))

        assertEquals(12345L, user.telegramMasterChatId)
        assertNull(user.telegramClientChatId)
        verify(userRepository).save(user)
    }
}
