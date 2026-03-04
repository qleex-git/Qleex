package com.qleex.auth

import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.bot.TelegramBotProperties
import com.qleex.users.enums.AuthProvider
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class TelegramAuthService(
    private val authService: AuthService,
    private val props: TelegramBotProperties,
) {
    private val log = LoggerFactory.getLogger(TelegramAuthService::class.java)

    @Transactional
    fun authenticate(dto: TelegramAuthDto): TokenResponseDto {
        val params = parseInitData(dto.initData)
        val receivedHash = params["hash"] ?: throw BadCredentialsException("Missing hash in initData")

        val resolvedContext = when {
            props.clientBot.isConfigured && validateHash(params, receivedHash, props.clientBot.token) ->
                AccountContext.CLIENT
            props.masterBot.isConfigured && validateHash(params, receivedHash, props.masterBot.token) ->
                AccountContext.MASTER
            else -> throw BadCredentialsException("Invalid Telegram initData signature")
        }

        log.debug("Telegram Mini App auth: resolved context={}", resolvedContext)

        val telegramUserId = extractTelegramUserId(params)
        val (user, isNewUser) = authService.findOrCreateUser(AuthProvider.TELEGRAM, telegramUserId, resolvedContext)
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
