package com.qleex.auth

import com.qleex.auth.dto.AuthVerifyResponseDto
import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.registration.RegistrationOutcome
import com.qleex.bot.TelegramBotProperties
import com.qleex.users.enums.AuthProvider
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class TelegramAuthService(
    private val authService: AuthService,
    private val objectMapper: ObjectMapper,
    private val props: TelegramBotProperties,
    private val miniAppProps: TelegramMiniAppProperties,
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(TelegramAuthService::class.java)

    @Transactional
    fun authenticate(
        dto: TelegramAuthDto,
        legalContext: com.qleex.legal.LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto {
        // 1. Feature flag
        if (!miniAppProps.enabled) {
            throw BadCredentialsException("Mini App auth is disabled")
        }

        // SECURITY: never log dto.initData, params, or receivedHash —
        // they contain user PII (id, name, username) and the HMAC hash.
        val params = parseInitData(dto.initData)
        val receivedHash = params["hash"] ?: throw BadCredentialsException("Authentication failed")

        // Try client bot token first, then master bot token. Resolved context is derived
        // from successful HMAC signature validation — NOT from request params, host header,
        // or claimed bot identity. This is the only cryptographically reliable way to determine
        // which bot issued the initData, since both bots use the same Telegram Mini App format.
        val resolvedContext = when {
            props.clientBot.isConfigured && validateHash(params, receivedHash, props.clientBot.token) ->
                AccountContext.CLIENT
            props.masterBot.isConfigured && validateHash(params, receivedHash, props.masterBot.token) ->
                AccountContext.MASTER
            else -> {
                meterRegistry.counter("tma.auth", "result", "invalid_signature").increment()
                throw BadCredentialsException("Authentication failed")
            }
        }

        val contextPrefix = resolvedContext.name.lowercase()

        // 3. auth_date freshness check
        val authDate = params["auth_date"]?.toLongOrNull()
            ?: throw BadCredentialsException("Authentication failed")
        if (authDate < 0) throw BadCredentialsException("Authentication failed")
        val now = clock.instant().epochSecond
        if (authDate > now + 60) {
            meterRegistry.counter("tma.auth", "result", "future_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("Authentication failed")
        }
        if (now - authDate > miniAppProps.initDataTtlSeconds) {
            meterRegistry.counter("tma.auth", "result", "expired_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("Authentication failed")
        }

        // 4. Replay protection
        val replayKey = "tma:replay:$contextPrefix:$receivedHash"
        val isNew = redisTemplate.opsForValue()
            .setIfAbsent(replayKey, "1", Duration.ofSeconds(miniAppProps.initDataTtlSeconds.toLong()))
        if (isNew != true) {
            meterRegistry.counter("tma.auth", "result", "replay_rejected", "context", contextPrefix).increment()
            throw BadCredentialsException("Authentication failed")
        }

        log.debug("Telegram Mini App auth: resolved context={}", resolvedContext)

        val telegramUserId = extractTelegramUserId(params)
        return when (val outcome = authService.findOrCreateUserOrPending(
            AuthProvider.TELEGRAM, telegramUserId, resolvedContext, legalContext,
        )) {
            is RegistrationOutcome.Existing -> {
                if (outcome.user.status in AuthService.BLOCKED_STATUSES) {
                    throw BadCredentialsException("Authentication failed")
                }
                meterRegistry.counter("tma.auth", "result", "success", "context", contextPrefix).increment()
                val tokens = authService.generateTokens(outcome.user, dto.deviceId, AuthProvider.TELEGRAM, isNewUser = false)
                AuthVerifyResponseDto.authenticated(tokens, AuthVerifyResponseDto.NEXT_HOME)
            }
            is RegistrationOutcome.NewCreated -> {
                if (outcome.user.status in AuthService.BLOCKED_STATUSES) {
                    throw BadCredentialsException("Authentication failed")
                }
                meterRegistry.counter("tma.auth", "result", "success", "context", contextPrefix).increment()
                val tokens = authService.generateTokens(outcome.user, dto.deviceId, AuthProvider.TELEGRAM, isNewUser = true)
                AuthVerifyResponseDto.authenticated(tokens, AuthVerifyResponseDto.NEXT_NAME)
            }
            is RegistrationOutcome.NewPending -> {
                meterRegistry.counter("tma.auth", "result", "pending", "context", contextPrefix).increment()
                AuthVerifyResponseDto.pending(outcome.rawToken, outcome.expiresInSeconds)
            }
        }
    }

    // initData with duplicate keys (e.g. `auth_date=1&auth_date=99999999`) was previously
    // last-write-wins via Map.toMap() — an attacker could craft a payload where the
    // HMAC-signed copy of a key was overwritten by an unsigned later copy after parsing,
    // bypassing the auth_date / hash checks. Reject any duplicate key outright.
    private fun parseInitData(initData: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (pair in initData.split("&")) {
            val idx = pair.indexOf('=')
            if (idx < 0) continue // skip malformed params
            val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            if (result.put(key, value) != null) {
                meterRegistry.counter("tma.auth", "result", "duplicate_key_rejected").increment()
                throw BadCredentialsException("Authentication failed")
            }
        }
        return result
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

        return java.security.MessageDigest.isEqual(
            computedHash.toByteArray(Charsets.UTF_8),
            receivedHash.toByteArray(Charsets.UTF_8),
        )
    }

    internal fun extractTelegramUserId(params: Map<String, String>): String {
        val userJson = params["user"] ?: throw BadCredentialsException("Authentication failed")
        return try {
            // Telegram user.id is parsed as Long for type validation, then converted to String
            // because downstream identity/provider mapping uses string identifiers uniformly.
            objectMapper.readValue(userJson, TelegramUserPayload::class.java).id.toString()
        } catch (e: JacksonException) {
            throw BadCredentialsException("Authentication failed")
        }
    }

    private data class TelegramUserPayload(val id: Long)

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
