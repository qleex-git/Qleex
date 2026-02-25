package com.qlee.auth

import com.qlee.security.JwtService
import com.qlee.testUser
import com.qlee.users.entity.User
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import com.qlee.users.enums.Role
import com.qlee.users.repository.RefreshTokenRepository
import com.qlee.users.repository.UserAuthIdentityRepository
import com.qlee.users.repository.UserRepository
import com.qlee.auth.dto.TelegramAuthDto
import com.qlee.users.entity.RefreshToken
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

    @Mock lateinit var jwtService: JwtService
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository
    @Mock lateinit var authService: AuthService

    private lateinit var telegramAuthService: TelegramAuthService

    private val botToken = "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11"
    private val refreshTokenExpiration = 2_592_000_000L

    @BeforeEach
    fun setUp() {
        telegramAuthService = TelegramAuthService(
            jwtService,
            userRepository,
            userAuthIdentityRepository,
            refreshTokenRepository,
            authService,
            botToken,
            refreshTokenExpiration,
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
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "12345", verified = true)
        val initData = buildValidInitData(12345)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "12345")).thenReturn(identity)
        whenever(authService.generateRawToken()).thenReturn("raw-refresh-token")
        whenever(jwtService.generateAccessToken(user)).thenReturn("access-token")

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        assertEquals("raw-refresh-token", result.refreshToken)
        verify(authService).saveRefreshToken(eq(user), eq("raw-refresh-token"), isNull())
    }

    @Test
    fun `authenticate creates new user when not found`() {
        val newUser = testUser()
        val initData = buildValidInitData(99999)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "99999")).thenReturn(null)
        whenever(userRepository.save(any<User>())).thenReturn(newUser)
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
        whenever(authService.generateRawToken()).thenReturn("raw-refresh-token")
        whenever(jwtService.generateAccessToken(newUser)).thenReturn("access-token")

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        verify(userRepository).save(any<User>())
        verify(userAuthIdentityRepository).save(any<UserAuthIdentity>())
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
        // Build valid hash but without user field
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
    fun `authenticate passes deviceId to saveRefreshToken`() {
        val user = testUser()
        val identity = UserAuthIdentity(user = user, provider = AuthProvider.TELEGRAM, providerUserId = "12345", verified = true)
        val initData = buildValidInitData(12345)

        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.TELEGRAM, "12345")).thenReturn(identity)
        whenever(authService.generateRawToken()).thenReturn("raw-refresh-token")
        whenever(jwtService.generateAccessToken(user)).thenReturn("access-token")

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData, deviceId = "my-device"))

        verify(authService).saveRefreshToken(eq(user), eq("raw-refresh-token"), eq("my-device"))
    }
}
