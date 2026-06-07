package com.qleex.bot

import com.qleex.auth.AccountContext
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.bot.dto.TelegramChat
import com.qleex.bot.dto.TelegramContact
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

    @Mock lateinit var auditService: com.qleex.audit.AuditService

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
            auditService = auditService,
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
    fun `handle ignores unknown commands`() {
        handler.handle(update("/unknown"))

        verifyNoInteractions(telegramBotClient)
    }

    @Test
    fun `app command re-sends the mini-app button`() {
        handler.handle(update("/app"))

        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), any(), eq("Открыть Qleex"), eq(miniAppUrl))
    }

    @Test
    fun `app-prefixed command like apple does not fire app`() {
        handler.handle(update("/apple"))

        verifyNoInteractions(telegramBotClient)
    }

    @Test
    fun `help command sends help text and the mini-app button`() {
        handler.handle(update("/help"))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("помощь") })
        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), any(), eq("Открыть Qleex"), eq(miniAppUrl))
    }

    @Test
    fun `registerBotCommands sets the client command menu`() {
        handler.registerBotCommands()

        verify(telegramBotClient).setMyCommands(argThat { map { it.first }.containsAll(listOf("start", "app", "help")) })
    }

    // --- phone-share (request_contact) binding + verification ---

    private fun contactUpdate(phone: String, contactUserId: Long?, chatId: Long = 12345L, fromUserId: Long = 99999L) =
        TelegramUpdate(
            updateId = 1,
            message = TelegramMessage(
                messageId = 1,
                from = TelegramUser(id = fromUserId),
                chat = TelegramChat(id = chatId, type = "private"),
                contact = TelegramContact(phoneNumber = phone, userId = contactUserId),
            ),
        )

    private fun tgIdentity(user: com.qleex.users.entity.User) =
        UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)

    @Test
    fun `shared contact that is not the sender's own is rejected, nothing saved`() {
        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 55555L, fromUserId = 99999L))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("своим") })
        verify(userRepository, never()).save(any())
        verify(userAuthIdentityRepository, never()).save(any())
    }

    @Test
    fun `shared contact without a telegram identity asks to log in first`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(null)

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("Сначала войдите") })
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `shared contact matching the account phone is verified and stamped`() {
        val user = testUser(role = Role.CLIENT)
        val uid = requireNotNull(user.id)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE))
            .thenReturn(UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79991112233", verified = true))

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        assertNotNull(user.telegramPhoneVerifiedAt)
        verify(userRepository).save(user)
        verify(telegramBotClient).sendMessageRemovingKeyboard(eq(12345L), argThat { contains("подтверждён") })
        verify(userAuthIdentityRepository, never()).save(any()) // no new identity — verification only
    }

    @Test
    fun `shared contact NOT matching the account phone is rejected, not stamped`() {
        val user = testUser(role = Role.CLIENT)
        val uid = requireNotNull(user.id)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE))
            .thenReturn(UserAuthIdentity(user = user, provider = AuthProvider.PHONE, providerUserId = "+79990000000", verified = true))

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        assertNull(user.telegramPhoneVerifiedAt)
        verify(userRepository, never()).save(any())
        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("не совпадает") })
    }

    @Test
    fun `first contact via bot binds the shared phone when free`() {
        val user = testUser(role = Role.CLIENT)
        val uid = requireNotNull(user.id)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE)).thenReturn(null)
        whenever(userAuthIdentityRepository.findAllByProviderAndProviderUserId(AuthProvider.PHONE, "+79991112233")).thenReturn(emptyList())

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(userAuthIdentityRepository).save(argThat { provider == AuthProvider.PHONE && providerUserId == "+79991112233" && verified && user.id == uid })
        assertNotNull(user.telegramPhoneVerifiedAt)
        verify(userRepository).save(user)
        verify(telegramBotClient).sendMessageRemovingKeyboard(eq(12345L), argThat { contains("привязан") })
        // The bind is an auth-method grant → audited.
        verify(auditService).log(
            action = eq("TELEGRAM_PHONE_BOUND"),
            actorId = eq(uid),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `master bot binds shared phone in MASTER context`() {
        val masterHandler = TelegramUpdateHandler(
            botContext = BotContext.MASTER,
            telegramBotClient = telegramBotClient,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            telegramLinkTokenRepository = telegramLinkTokenRepository,
            miniAppUrl = miniAppUrl,
            telegramLoginService = null,
            clock = clock,
            auditService = auditService,
        )
        val user = testUser(role = Role.MASTER)
        val uid = requireNotNull(user.id)
        val tg = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true, accountContext = AccountContext.MASTER)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.MASTER)).thenReturn(tg)
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE)).thenReturn(null)
        whenever(userAuthIdentityRepository.findAllByProviderAndProviderUserId(AuthProvider.PHONE, "+79991112233")).thenReturn(emptyList())

        masterHandler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(userAuthIdentityRepository).save(argThat { provider == AuthProvider.PHONE && accountContext == AccountContext.MASTER && verified })
        verify(telegramBotClient).sendMessageRemovingKeyboard(eq(12345L), argThat { contains("привязан") })
    }

    @Test
    fun `bind refused cross-context when phone belongs to a different user in another context`() {
        // HIGH-fix: the same phone can be a CLIENT identity of user A AND a MASTER
        // identity of user B (unique key includes account_context). The conflict check
        // must look across ALL contexts and block when ANY owner is a different user.
        val user = testUser(role = Role.CLIENT)
        val uid = requireNotNull(user.id)
        val other = testUser(id = java.util.UUID.fromString("00000000-0000-0000-0000-0000000000aa"))
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE)).thenReturn(null)
        whenever(userAuthIdentityRepository.findAllByProviderAndProviderUserId(AuthProvider.PHONE, "+79991112233"))
            .thenReturn(listOf(UserAuthIdentity(user = other, provider = AuthProvider.PHONE, providerUserId = "+79991112233", verified = true, accountContext = AccountContext.MASTER)))

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(userAuthIdentityRepository, never()).save(any())
        verify(telegramBotClient).sendMessageRemovingKeyboard(eq(12345L), argThat { contains("другому аккаунту") })
    }

    @Test
    fun `first contact via bot refuses a phone already bound to another account`() {
        val user = testUser(role = Role.CLIENT)
        val uid = requireNotNull(user.id)
        val other = testUser(id = java.util.UUID.fromString("00000000-0000-0000-0000-000000000099"))
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE)).thenReturn(null)
        whenever(userAuthIdentityRepository.findAllByProviderAndProviderUserId(AuthProvider.PHONE, "+79991112233"))
            .thenReturn(listOf(UserAuthIdentity(user = other, provider = AuthProvider.PHONE, providerUserId = "+79991112233", verified = true)))

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(userAuthIdentityRepository, never()).save(any())
        verify(userRepository, never()).save(any())
        verify(telegramBotClient).sendMessageRemovingKeyboard(eq(12345L), argThat { contains("другому аккаунту") })
    }

    @Test
    fun `shared non-RU phone gets a friendly unsupported message, nothing saved`() {
        val user = testUser(role = Role.CLIENT)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))

        handler.handle(contactUpdate(phone = "+12025551234", contactUserId = 99999L))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("+7") })
        verify(userRepository, never()).save(any())
        verify(userAuthIdentityRepository, never()).save(any())
    }

    @Test
    fun `blocked (banned) user cannot bind phone via bot`() {
        val user = testUser(role = Role.CLIENT, status = com.qleex.users.enums.UserStatus.BANNED)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("недоступен") })
        verify(userAuthIdentityRepository, never()).save(any())
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `staff account cannot bind phone via bot — audited, no save`() {
        val user = testUser(role = Role.SUPPORT)
        val uid = requireNotNull(user.id)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))
        whenever(userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(uid, AuthProvider.PHONE)).thenReturn(null)

        handler.handle(contactUpdate(phone = "+79991112233", contactUserId = 99999L))

        verify(userAuthIdentityRepository, never()).save(any())
        verify(telegramBotClient).sendMessage(eq(12345L), argThat { contains("недоступно") })
        verify(auditService).log(
            action = eq("STAFF_PHONE_BIND_BLOCKED"),
            actorId = eq(uid),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `returning unverified user is prompted with the share-phone button`() {
        val user = testUser(role = Role.CLIENT)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(tgIdentity(user))

        handler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithContactButton(eq(12345L), argThat { contains("подтвердить номер") }, argThat { contains("Поделиться номером") })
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
