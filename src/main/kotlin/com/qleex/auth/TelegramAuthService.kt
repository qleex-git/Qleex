package com.qleex.auth

import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.bot.TelegramBotProperties
import com.qleex.users.enums.AuthProvider
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class TelegramAuthService(
    private val authService: AuthService,
    private val props: TelegramBotProperties,
    private val miniAppProps: TelegramMiniAppProperties,
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(TelegramAuthService::class.java)

    @Transactional
    fun authenticate(dto: TelegramAuthDto): TokenResponseDto {
        // 1. Feature flag
        if (!miniAppProps.enabled) {
            throw BadCredentialsException("Mini App auth is disabled")
        }

        // SECURITY: never log dto.initData, params, or receivedHash —
        // they contain user PII (id, name, username) and the HMAC hash.
        val params = parseInitData(dto.initData)
        val receivedHash = params["hash"] ?: throw BadCredentialsException("Missing hash in initData")

        // 2. HMAC signature validation
        val resolvedContext = when {
            props.clientBot.isConfigured && validateHash(params, receivedHash, props.clientBot.token) ->
                AccountContext.CLIENT
            props.masterBot.isConfigured && validateHash(params, receivedHash, props.masterBot.token) ->
                AccountContext.MASTER
            else -> {
                meterRegistry.counter("tma.auth", "result", "invalid_signature").increment()
                throw BadCredentialsException("Invalid Telegram initData signature")
            }
        }

        val contextPrefix = resolvedContext.name.lowercase()

        // 3. auth_date freshness check
        val authDate = params["auth_date"]?.toLongOrNull()
            ?: throw BadCredentialsException("Missing auth_date")
        val now = Instant.now().epochSecond
        if (authDate > now + 60) {
            meterRegistry.counter("tma.auth", "result", "future_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("auth_date is in the future")
        }
        if (now - authDate > miniAppProps.initDataTtlSeconds) {
            meterRegistry.counter("tma.auth", "result", "expired_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("initData expired")
        }

        // 4. Replay protection
        val replayKey = "tma:replay:$contextPrefix:$receivedHash"
        val isNew = redisTemplate.opsForValue()
            .setIfAbsent(replayKey, "1", Duration.ofSeconds(miniAppProps.initDataTtlSeconds.toLong()))
        if (isNew != true) {
            meterRegistry.counter("tma.auth", "result", "replay_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("initData already used")
        }

        log.debug("Telegram Mini App auth: resolved context={}", resolvedContext)

        val telegramUserId = extractTelegramUserId(params)
        val (user, isNewUser) = authService.findOrCreateUser(AuthProvider.TELEGRAM, telegramUserId, resolvedContext)

        meterRegistry.counter("tma.auth", "result", "success", "context", contextPrefix).increment()
        return authService.generateTokens(user, dto.deviceId, isNewUser)
    }

    private fun parseInitData(initData: String): Map<String, String> =
        initData.split("&").associate { pair ->
            val idx = pair.indexOf('=')
            val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            key to value
        }

    internal fun validateHash(params: Map<String, String>, receivedHash: String, botToken: String): Boolean {
        val dataCheckString = params
            .filterKeys { it != "hash" }
            .entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}=${it.value}" }

        val secretKey = hmacSha256("WebAppData".toByteArray(), botToken.toByteArray())
        val computedHash = hmacSha256(secretKey, dataCheckString.toByteArray())
            .joinToString("") { "%02x".format(it) }

        return computedHash == receivedHash
    }

    internal fun extractTelegramUserId(params: Map<String, String>): String {
        val userJson = params["user"] ?: throw BadCredentialsException("Missing user in initData")
        return Regex(""""id"\s*:\s*(\d+)""").find(userJson)?.groupValues?.get(1)
            ?: throw BadCredentialsException("Missing user.id in initData")
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
