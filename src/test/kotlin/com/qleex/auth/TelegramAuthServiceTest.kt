package com.qleex.auth

import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.bot.TelegramBotProperties
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.security.authentication.BadCredentialsException
import tools.jackson.databind.json.JsonMapper
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TelegramAuthServiceTest {

    @Mock lateinit var authService: AuthService

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    @Mock lateinit var meterRegistry: MeterRegistry

    @Mock lateinit var counter: Counter

    private lateinit var telegramAuthService: TelegramAuthService
    private val objectMapper = JsonMapper.builder().build()

    private val clientBotToken = "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11"
    private val masterBotToken = "654321:XYZ-MasterBotToken-abcdef123456"

    private val props = TelegramBotProperties(
        clientBot = TelegramBotProperties.BotConfig(token = clientBotToken, username = "TestBot"),
        masterBot = TelegramBotProperties.BotConfig(token = masterBotToken, username = "TestProBot"),
    )

    private var miniAppProps = TelegramMiniAppProperties()
    private val clock = Clock.systemUTC()

    @BeforeEach
    fun setUp() {
        miniAppProps = TelegramMiniAppProperties()
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any<String>(), any<String>(), any<Duration>())).thenReturn(true)
        whenever(meterRegistry.counter(any<String>(), any<String>(), any<String>())).thenReturn(counter)
        whenever(meterRegistry.counter(any<String>(), any<String>(), any<String>(), any<String>(), any<String>())).thenReturn(counter)
        telegramAuthService = TelegramAuthService(authService, objectMapper, props, miniAppProps, redisTemplate, meterRegistry, clock)
    }

    private fun buildValidInitData(
        telegramUserId: Long = 12345,
        token: String = clientBotToken,
        authDate: Long = System.currentTimeMillis() / 1000,
    ): String {
        val userJson = """{"id":$telegramUserId,"first_name":"Test","last_name":"User"}"""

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

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        assertEquals("refresh-token", result.refreshToken)
        assertEquals(false, result.isNewUser)
    }

    @Test
    fun `authenticate creates new user when not found`() {
        val newUser = testUser()
        val initData = buildValidInitData(99999, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token", isNewUser = true)

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("99999"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.NewCreated(newUser))
        whenever(authService.generateTokens(eq(newUser), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(true))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        assertEquals("access-token", result.accessToken)
        assertEquals(true, result.isNewUser)
    }

    @Test
    fun `authenticate throws on invalid hash`() {
        val initData = "user=%7B%22id%22%3A12345%7D&auth_date=${System.currentTimeMillis() / 1000}&hash=invalidhash"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate throws on missing hash`() {
        val initData = "user=%7B%22id%22%3A12345%7D&auth_date=${System.currentTimeMillis() / 1000}"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate throws on missing user in initData`() {
        val authDate = System.currentTimeMillis() / 1000
        val params = mapOf("auth_date" to authDate.toString())
        val dataCheckString = params.entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}=${it.value}" }
        val secretKey = hmacSha256("WebAppData".toByteArray(), clientBotToken.toByteArray())
        val hash = hmacSha256(secretKey, dataCheckString.toByteArray())
            .joinToString("") { "%02x".format(it) }

        val initData = "auth_date=$authDate&hash=$hash"

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    @Test
    fun `authenticate passes deviceId to generateTokens`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "access-token", refreshToken = "refresh-token")

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), eq("my-device"), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData, deviceId = "my-device"))

        verify(authService).generateTokens(eq(user), eq("my-device"), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))
    }

    // --- P2-B: dual signature ---

    @Test
    fun `client initData validated by client token returns CLIENT context`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "client-access", refreshToken = "refresh")

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        verify(authService).findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())
        assertEquals("client-access", result.accessToken)
    }

    @Test
    fun `master initData validated by master token returns MASTER context`() {
        val user = testUser(role = com.qleex.users.enums.Role.MASTER, accountContext = AccountContext.MASTER)
        val initData = buildValidInitData(12345, masterBotToken)
        val tokens = TokenResponseDto(accessToken = "master-access", refreshToken = "refresh")

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.MASTER), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        val result = telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        verify(authService).findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.MASTER), anyOrNull())
        assertEquals("master-access", result.accessToken)
    }

    @Test
    fun `initData not matching either token throws Unauthorized`() {
        val initData = buildValidInitData(12345, "completely-wrong-token")

        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
    }

    // --- TMA hardening ---

    @Test
    fun `authenticate rejects expired auth_date`() {
        val expiredAuthDate = System.currentTimeMillis() / 1000 - 600 // 10 min ago
        val initData = buildValidInitData(12345, clientBotToken, authDate = expiredAuthDate)

        val ex = assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
        assertEquals("Authentication failed", ex.message)
    }

    @Test
    fun `authenticate rejects auth_date in the future`() {
        val futureAuthDate = System.currentTimeMillis() / 1000 + 120 // 2 min ahead
        val initData = buildValidInitData(12345, clientBotToken, authDate = futureAuthDate)

        val ex = assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
        assertEquals("Authentication failed", ex.message)
    }

    @Test
    fun `authenticate rejects replay initData`() {
        whenever(valueOps.setIfAbsent(any<String>(), any(), any<Duration>())).thenReturn(false)

        val initData = buildValidInitData(12345, clientBotToken)

        val ex = assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
        assertEquals("Authentication failed", ex.message)
    }

    @Test
    fun `authenticate stores replay key with hash as identifier`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        // Extract hash from initData for verification
        val params = initData.split("&").associate { pair ->
            val idx = pair.indexOf('=')
            java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8) to
                java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
        }
        val expectedHash = params["hash"]!!
        verify(valueOps).setIfAbsent(
            eq("tma:replay:client:$expectedHash"),
            eq("1"),
            eq(Duration.ofSeconds(300)),
        )
    }

    @Test
    fun `authenticate rejects when feature flag disabled`() {
        miniAppProps = TelegramMiniAppProperties(enabled = false)
        telegramAuthService = TelegramAuthService(authService, objectMapper, props, miniAppProps, redisTemplate, meterRegistry, clock)

        val initData = buildValidInitData(12345, clientBotToken)

        val ex = assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.authenticate(TelegramAuthDto(initData = initData))
        }
        assertEquals("Mini App auth is disabled", ex.message)
    }

    @Test
    fun `authenticate increments success metric`() {
        val user = testUser()
        val initData = buildValidInitData(12345, clientBotToken)
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")

        whenever(authService.findOrCreateUserOrPending(eq(AuthProvider.TELEGRAM), eq("12345"), eq(AccountContext.CLIENT), anyOrNull())).thenReturn(com.qleex.auth.registration.RegistrationOutcome.Existing(user))
        whenever(authService.generateTokens(eq(user), isNull(), eq(com.qleex.users.enums.AuthProvider.TELEGRAM), eq(false))).thenReturn(tokens)

        telegramAuthService.authenticate(TelegramAuthDto(initData = initData))

        verify(meterRegistry).counter("tma.auth", "result", "success", "context", "client")
        verify(counter).increment()
    }

    // --- extractTelegramUserId edge cases ---

    @Test
    fun `extractTelegramUserId throws on malformed JSON`() {
        val params = mapOf("user" to "{not valid json")
        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.extractTelegramUserId(params)
        }
    }

    @Test
    fun `extractTelegramUserId throws on missing id field`() {
        val params = mapOf("user" to """{"first_name":"Test"}""")
        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.extractTelegramUserId(params)
        }
    }

    @Test
    fun `extractTelegramUserId throws on non-numeric id`() {
        val params = mapOf("user" to """{"id":"abc"}""")
        assertThrows(BadCredentialsException::class.java) {
            telegramAuthService.extractTelegramUserId(params)
        }
    }

    @Test
    fun `extractTelegramUserId returns id with extra fields`() {
        val params = mapOf("user" to """{"id":123,"first_name":"A","username":"test"}""")
        assertEquals("123", telegramAuthService.extractTelegramUserId(params))
    }
}
