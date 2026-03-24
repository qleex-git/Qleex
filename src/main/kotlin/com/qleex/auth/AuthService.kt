package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.consent.ConsentService
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.EmailSender
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.auth.sender.PhoneNormalizer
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
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Service
class AuthService(
    private val consentService: ConsentService,
    private val otpCodeService: OtpCodeService,
    private val phoneCodeDeliveryService: PhoneCodeDeliveryService,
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
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val otpCooldownSeconds: Int = 60,
    @Value("\${app.auth.otp.ttl-seconds}") private val otpTtlSeconds: Int = 300,
) {
    fun requestPhoneOtp(phone: String, channel: DeliveryChannel = DeliveryChannel.TELEGRAM): PhoneOtpResponseDto {
        val normalized = PhoneNormalizer.normalize(phone)
        val issue = otpCodeService.generate(normalized, OtpType.PHONE)
        val result = phoneCodeDeliveryService.send(normalized, issue.code, channel, issue.otpId)
        meterRegistry.counter("otp.delivery",
            "type", "PHONE", "provider", result.channel.name.lowercase()).increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf(
                "type" to "PHONE",
                "identifier" to maskIdentifier(normalized),
                "channel" to result.channel.name,
            )))
        return PhoneOtpResponseDto(
            deliveryChannel = result.channel,
            cooldownSeconds = otpCooldownSeconds,
            expiresInSeconds = otpTtlSeconds,
        )
    }

    @Transactional
    fun verifyPhoneOtp(dto: PhoneOtpVerifyDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto =
        verifyOtpAndIssueTokens(PhoneNormalizer.normalize(dto.phone), dto.code, dto.deviceId, OtpType.PHONE, AuthProvider.PHONE, context)

    fun requestEmailOtp(email: String) {
        val normalized = EmailNormalizer.normalize(email)
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL)
        emailSender.sendEmail(normalized, "Qleex: код для входа", "Ваш код: ${issue.code}")
        meterRegistry.counter("otp.requests", "type", "EMAIL").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL", "identifier" to maskIdentifier(normalized))))
    }

    @Transactional
    fun verifyEmailOtp(dto: EmailOtpVerifyDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto =
        verifyOtpAndIssueTokens(EmailNormalizer.normalize(dto.email), dto.code, dto.deviceId, OtpType.EMAIL, AuthProvider.EMAIL, context)

    private fun verifyOtpAndIssueTokens(
        identifier: String,
        code: String,
        deviceId: String?,
        otpType: OtpType,
        provider: AuthProvider,
        context: AccountContext,
    ): TokenResponseDto {
        if (!otpCodeService.verify(identifier, otpType, code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name, "identifier" to maskIdentifier(identifier))))
            throw BadCredentialsException("Invalid OTP code")
        }

        val (user, isNewUser) = findOrCreateUser(provider, identifier, context)
        meterRegistry.counter("auth.logins", "provider", provider.name).increment()
        auditService.log(action = "OTP_VERIFIED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name)))

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, deviceId)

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

        // Refresh token reuse detection (RFC 6749 §10.4): if a token hash was previously
        // marked as "used" in Redis, this is a replay of a rotated token — likely stolen.
        // Revoke all refresh tokens for this user to force re-authentication on all devices.
        // Note: access tokens may continue until natural expiry unless separately invalidated.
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

        // Device binding: mismatch blocks only when BOTH stored and presented deviceId are non-null.
        // This means: (a) legacy tokens without deviceId remain refreshable (backwards compat),
        // (b) requests without deviceId skip this check (client didn't opt into binding).
        // Strict binding applies only when the token was originally bound AND the request also
        // presents a deviceId — prevents token theft when attacker doesn't know the deviceId.
        if (refreshToken.deviceId != null && dto.deviceId != null &&
            refreshToken.deviceId != dto.deviceId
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
        if (deviceId != null && user.id != null) {
            consentService.mergeOnLogin(deviceId, user.id!!)
        }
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

    private fun maskIdentifier(id: String): String = when {
        id.startsWith("+") -> id.take(4) + "***" + id.takeLast(2)
        id.contains("@") -> id.take(2) + "***@" + id.substringAfter("@")
        else -> "***"
    }

    private fun hashToken(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(token.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }
}
