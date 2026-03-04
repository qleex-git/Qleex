package com.qleex.auth

import tools.jackson.databind.ObjectMapper
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.EmailSender
import com.qleex.auth.sender.SmsSender
import com.qleex.audit.AuditService
import com.qleex.security.JwtService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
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
    private val otpCodeService: OtpCodeService,
    private val smsSender: SmsSender,
    private val emailSender: EmailSender,
    private val auditService: AuditService,
    private val jwtService: JwtService,
    private val objectMapper: ObjectMapper,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val refreshTokenReuseService: RefreshTokenReuseService,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
) {
    fun requestPhoneOtp(phone: String) {
        val code = otpCodeService.generate(phone, OtpType.PHONE)
        smsSender.sendSms(phone, "Qleex: код $code")
        meterRegistry.counter("otp.requests", "type", "PHONE").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "PHONE", "identifier" to phone)))
    }

    @Transactional
    fun verifyPhoneOtp(dto: PhoneOtpVerifyDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto {
        if (!otpCodeService.verify(dto.phone, OtpType.PHONE, dto.code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "PHONE", "identifier" to dto.phone)))
            throw BadCredentialsException("Invalid OTP code")
        }

        val (user, isNewUser) = findOrCreateUser(AuthProvider.PHONE, dto.phone, context)
        meterRegistry.counter("auth.logins", "provider", "PHONE").increment()
        auditService.log(action = "OTP_VERIFIED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "PHONE")))

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, dto.deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
    }

    fun requestEmailOtp(email: String) {
        val code = otpCodeService.generate(email, OtpType.EMAIL)
        emailSender.sendEmail(email, "Qleex: код для входа", "Ваш код: $code")
        meterRegistry.counter("otp.requests", "type", "EMAIL").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL", "identifier" to email)))
    }

    @Transactional
    fun verifyEmailOtp(dto: EmailOtpVerifyDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto {
        if (!otpCodeService.verify(dto.email, OtpType.EMAIL, dto.code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL", "identifier" to dto.email)))
            throw BadCredentialsException("Invalid OTP code")
        }

        val (user, isNewUser) = findOrCreateUser(AuthProvider.EMAIL, dto.email, context)
        meterRegistry.counter("auth.logins", "provider", "EMAIL").increment()
        auditService.log(action = "OTP_VERIFIED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL")))

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, dto.deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
    }

    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun refresh(dto: RefreshRequestDto): TokenResponseDto {
        val tokenHash = hashToken(dto.refreshToken)
        val refreshToken = refreshTokenRepository.findByTokenHash(tokenHash)

        if (refreshToken == null) {
            val compromisedUserId = refreshTokenReuseService.checkReuse(tokenHash)
            if (compromisedUserId != null) {
                refreshTokenRepository.deleteAllByUserId(compromisedUserId)
                auditService.log(
                    action = "REFRESH_TOKEN_REUSE_DETECTED",
                    actorId = compromisedUserId,
                    entityType = "AUTH",
                )
            }
            throw BadCredentialsException("Invalid refresh token")
        }

        if (refreshToken.expiresAt.isBefore(Instant.now())) {
            refreshTokenRepository.delete(refreshToken)
            throw BadCredentialsException("Refresh token expired")
        }

        val user = refreshToken.user

        if (refreshToken.deviceId != null && dto.deviceId != null
            && refreshToken.deviceId != dto.deviceId
        ) {
            refreshTokenRepository.delete(refreshToken)
            auditService.log(
                action = "REFRESH_DEVICE_MISMATCH",
                actorId = user.id,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(
                    mapOf("expected" to refreshToken.deviceId, "received" to dto.deviceId)
                ),
            )
            throw BadCredentialsException("Device mismatch")
        }

        val deviceId = refreshToken.deviceId ?: dto.deviceId
        refreshTokenReuseService.markAsUsed(tokenHash, user.id!!)
        refreshTokenRepository.delete(refreshToken)

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, deviceId)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
        )
    }

    @Transactional
    fun findOrCreateUser(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
    ): Pair<User, Boolean> {
        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(provider, providerUserId, context)
        if (existingIdentity != null) {
            return Pair(existingIdentity.user, false)
        }

        val user = userRepository.save(User(role = context.toRole(), accountContext = context))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = provider,
                providerUserId = providerUserId,
                verified = true,
                accountContext = context,
            ),
        )
        auditService.log(action = "USER_REGISTERED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("provider" to provider.name, "context" to context.name)))
        return Pair(user, true)
    }

    fun generateTokens(user: User, deviceId: String?, isNewUser: Boolean = false): TokenResponseDto {
        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, deviceId)
        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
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
