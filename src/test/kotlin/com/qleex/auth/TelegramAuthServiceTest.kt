package com.qleex.auth

import com.qleex.auth.AccountContext
import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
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

    private val botToken = "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11"

    @BeforeEach
    fun setUp() {
        telegramAuthService = TelegramAuthService(
            authService,
            botToken,
        )
    }

    private fun buildValidInitData(telegramUserId: Long = 12345): String {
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

        val secretKey = hmacSha256("WebAppData".toByteArray(), botToken.toByteArray())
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
        val initData = buildValidInitData(12345)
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
        val initData = buildValidInitData(99999)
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
        val secretKey = hmacSha256("WebAppData".toByteArray(), botToken.toByteArray())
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
        val initData = buildValidInitData(12345)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token")

        whenever(authService.findOrCreateUser(AuthProvider.TELEGRAM, "12345", AccountContext.CLIENT)).thenReturn(Pair(user, false))
        whenever(authService.generateTokens(eq(user), eq("my-device"), eq(false))).thenReturn(tokens)

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData, deviceId = "my-device"))

        verify(authService).generateTokens(eq(user), eq("my-device"), eq(false))
    }
}
