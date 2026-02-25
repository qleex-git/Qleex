package com.qlee.auth

import com.qlee.auth.dto.TelegramAuthDto
import com.qlee.auth.dto.TokenResponseDto
import com.qlee.security.JwtService
import com.qlee.users.entity.User
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import com.qlee.users.enums.Role
import com.qlee.users.repository.RefreshTokenRepository
import com.qlee.users.repository.UserAuthIdentityRepository
import com.qlee.users.repository.UserRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@Service
class TelegramAuthService(
    private val jwtService: JwtService,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val authService: AuthService,
    @Value("\${app.telegram.bot-token}") private val botToken: String,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
) {
    @Transactional
    fun authenticate(dto: TelegramAuthDto): TokenResponseDto {
        val params = parseInitData(dto.initData)
        val receivedHash = params["hash"] ?: throw BadCredentialsException("Missing hash in initData")

        if (!validateHash(params, receivedHash)) {
            throw BadCredentialsException("Invalid Telegram initData signature")
        }

        val telegramUserId = extractTelegramUserId(params)
        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserId(AuthProvider.TELEGRAM, telegramUserId)
        val isNewUser = existingIdentity == null
        val user = existingIdentity?.user ?: createTelegramUser(telegramUserId)

        val rawRefreshToken = authService.generateRawToken()
        authService.saveRefreshToken(user, rawRefreshToken, dto.deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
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

    private fun createTelegramUser(telegramUserId: String): User {
        val user = userRepository.save(User(role = Role.CLIENT))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.TELEGRAM,
                providerUserId = telegramUserId,
                verified = true,
            ),
        )
        return user
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}
