package com.qlee.auth

import com.qlee.auth.dto.OtpVerifyDto
import com.qlee.auth.dto.RefreshRequestDto
import com.qlee.auth.dto.TokenResponseDto
import com.qlee.security.JwtService
import com.qlee.users.entity.RefreshToken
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
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Service
class AuthService(
    private val otpService: OtpService,
    private val jwtService: JwtService,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
) {
    fun requestOtp(phone: String) {
        otpService.sendOtp(phone)
    }

    @Transactional
    fun verifyOtpAndAuthenticate(dto: OtpVerifyDto): TokenResponseDto {
        if (!otpService.verifyOtp(dto.identifier, dto.code)) {
            throw BadCredentialsException("Invalid OTP code")
        }

        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserId(AuthProvider.PHONE, dto.identifier)
        val isNewUser = existingIdentity == null
        val user = existingIdentity?.user ?: createUserWithPhone(dto.identifier)

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, dto.deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
    }

    @Transactional
    fun refresh(dto: RefreshRequestDto): TokenResponseDto {
        val tokenHash = hashToken(dto.refreshToken)
        val refreshToken = refreshTokenRepository.findByTokenHash(tokenHash)
            ?: throw BadCredentialsException("Invalid refresh token")

        if (refreshToken.expiresAt.isBefore(Instant.now())) {
            refreshTokenRepository.delete(refreshToken)
            throw BadCredentialsException("Refresh token expired")
        }

        val user = refreshToken.user
        val deviceId = refreshToken.deviceId
        refreshTokenRepository.delete(refreshToken)

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
        )
    }

    private fun createUserWithPhone(phone: String): User {
        val user = userRepository.save(User(role = Role.CLIENT))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.PHONE,
                providerUserId = phone,
                verified = true,
            ),
        )
        return user
    }

    fun generateRawToken(): String =
        Base64.getUrlEncoder().encodeToString(UUID.randomUUID().toString().toByteArray())

    fun saveRefreshToken(user: User, rawToken: String, deviceId: String?) {
        refreshTokenRepository.save(
            RefreshToken(
                user = user,
                tokenHash = hashToken(rawToken),
                deviceId = deviceId,
                expiresAt = Instant.now().plusMillis(refreshTokenExpiration),
            ),
        )
    }

    private fun hashToken(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(token.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }
}
