package com.qleex.auth

import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.users.enums.AuthProvider
import com.qleex.auth.AccountContext
import org.springframework.beans.factory.annotation.Value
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
    @Value("\${app.telegram.bot-token}") private val botToken: String,
) {
    @Transactional
    fun authenticate(dto: TelegramAuthDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto {
        val params = parseInitData(dto.initData)
        val receivedHash = params["hash"] ?: throw BadCredentialsException("Missing hash in initData")

        if (!validateHash(params, receivedHash)) {
            throw BadCredentialsException("Invalid Telegram initData signature")
        }

        val telegramUserId = extractTelegramUserId(params)
        val (user, isNewUser) = authService.findOrCreateUser(AuthProvider.TELEGRAM, telegramUserId, context)

        return authService.generateTokens(user, dto.deviceId, isNewUser)
    }

    private fun parseInitData(initData: String): Map<String, String> =
        initData.split("&").associate { pair ->
            val idx = pair.indexOf('=')
            val key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8)
            val value = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8)
            key to value
        }

    private fun validateHash(params: Map<String, String>, receivedHash: String): Boolean {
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

    private fun extractTelegramUserId(params: Map<String, String>): String {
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
