package com.qleex.auth

import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.bot.TelegramBotProperties
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.security.authentication.BadCredentialsException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@ExtendWith(MockitoExtension::class)
class TelegramAuthServiceTest {

    @Mock lateinit var authService: AuthService

    private lateinit var telegramAuthService: TelegramAuthService

    private val clientBotToken = "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11"
    private val masterBotToken = "654321:XYZ-MasterBotToken-abcdef123456"

    private val props = TelegramBotProperties(
        clientBot = TelegramBotProperties.BotConfig(token = clientBotToken, username = "TestBot"),
        masterBot = TelegramBotProperties.BotConfig(token = masterBotToken, username = "TestProBot"),
    )

    @BeforeEach
    fun setUp() {
        telegramAuthService = TelegramAuthService(authService, props)
    }

    private fun buildValidInitData(telegramUserId: Long = 12345, token: String = clientBotToken): String {
        val userJson = """{"id":$telegramUserId,"first_name":"Test","last_name":"User"}"""
        val authDate = System.currentTimeMillis() / 1000

        val params = mapOf(
            "user" to userJson,
            "auth_date" to authDate.toString(),
            "query_id" to "test-query-id",
        )

        val dataCheckString = params.entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}=${it.value}" }

        val secretKey = hmacSha256("WebAppData".toByteArray(), token.toByteArray())
        val hash = hmacSha256(secretKey, dataCheckString.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val allParams = params + ("hash" to hash)
        return allParams.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, StandardCharsets.UTF_8)}=${URLEncoder.encode(v, StandardCharsets.UTF_8)}"
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    @Test
    fun `authenticate returns tokens for valid initData with existing user`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token", isNewUser = false)

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        assertEquals("refresh-token", result.refreshToken)
        assertFalse(result.isNewUser)
    }

    @Test
    fun `authenticate creates new user when not found`() {
        val newUser = testUser()
        val initData = buildValidInitData(99999, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token", isNewUser = true)

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "99999", AccountContext.CLIENT)).thenReturn(Pair(newUser, true))
        whenever(authService.generateTokens(eq(newUser), isNull(), eq(true))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        assertTrue(result.isNewUser)
    }

    @Test
    fun `authenticate throws on invalid hash`() {
        val initData = "user=%7B%22id%22%3A12345%7D&auth_date=1234567890&hash=invalidhash"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate throws on missing hash`() {
        val initData = "user=%7B%22id%22%3A12345%7D&auth_date=1234567890"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate throws on missing user in initData`() {
        val params = mapOf("auth_date" to "1234567890")
        val dataCheckString = params.entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}=${it.value}" }
        val secretKey = hmacSha256("WebAppData".toByteArray(), clientBotToken.toByteArray())
        val hash = hmacSha256(secretKey, dataCheckString.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val initData = "auth_date=1234567890&hash=$hash"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate passes deviceId to generateTokens`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token")

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), eq("my-device"), eq(false))).thenReturn(tokens)

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData, deviceId = "my-device"))

        verify(authService).generateTokens(eq(user), eq("my-device"), eq(false))
    }

    // --- P2-B: dual signature ---

    @Test
    fun `client initData validated by client token returns CLIENT context`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "client-access", refreshToken = "refresh")

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        verify(authService).findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)
        assertEquals("client-access", result.accessToken)
    }

    @Test
    fun `master initData validated by master token returns MASTER context`() {
        val user = testUser(role = com.qleex.users.enums.Role.MASTER, accountContext = AccountContext.MASTER)
        val initData = buildValidInitData(12345, masterBotToken)
        val tokens = TokenResponseDto(accessToken = "master-access", refreshToken = "refresh")

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.MASTER)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), isNull(), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        verify(authService).findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.MASTER)
        assertEquals("master-access", result.accessToken)
    }

    @Test
    fun `initData not matching either token throws Unauthorized`() {
        val initData = buildValidInitData(12345, "completely-wrong-token")

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }
}
