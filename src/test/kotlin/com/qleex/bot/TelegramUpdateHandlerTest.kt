package com.qleex.bot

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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant

@ExtendWith(MockitoExtension::class)
class TelegramUpdateHandlerTest {

    @Mock lateinit var telegramBotClient: TelegramBotClient
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var telegramLinkTokenRepository: TelegramLinkTokenRepository

    private lateinit var handler: TelegramUpdateHandler

    private val miniAppUrl = "https://qleex.com"

    @BeforeEach
    fun setUp() {
        handler = TelegramUpdateHandler(
            telegramBotClient,
            userRepository,
            userAuthIdentityRepository,
            telegramLinkTokenRepository,
            miniAppUrl,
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
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "99999")).thenReturn(identity)

        handler.handle(update("/start"))

        verify(userRepository).save(user)
        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), argThat { contains("С возвращением") }, any(), eq(miniAppUrl))
    }

    @Test
    fun `start with already linked chatId does not re-save`() {
        val user = testUser(role = Role.CLIENT, telegramClientChatId = 12345L)
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "99999", verified = true)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "99999")).thenReturn(identity)

        handler.handle(update("/start"))

        verify(userRepository, never()).save(any())
    }

    // --- /start without existing user ---

    @Test
    fun `start for unknown user sends new welcome`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "99999")).thenReturn(null)

        handler.handle(update("/start"))

        verify(telegramBotClient).sendMessageWithWebAppButton(eq(12345L), argThat { contains("Привет") }, any(), eq(miniAppUrl))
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
            telegramBotClient, userRepository, userAuthIdentityRepository, telegramLinkTokenRepository, "",
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "99999")).thenReturn(null)

        handlerNoApp.handle(update("/start"))

        verify(telegramBotClient).sendMessage(eq(12345L), any())
        verify(telegramBotClient, never()).sendMessageWithWebAppButton(any(), any(), any(), any())
    }
}
