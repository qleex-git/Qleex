package com.qleex.auth

import com.qleex.audit.AuditService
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
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.consent.ConsentService
import com.qleex.security.JwtService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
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
    private val accessTokenBlocklistService: AccessTokenBlocklistService,
    private val passwordEncoder: PasswordEncoder,
    private val staffAuthProperties: StaffAuthProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val otpCooldownSeconds: Int = 60,
    @Value("\${app.auth.otp.ttl-seconds}") private val otpTtlSeconds: Int = 300,
) {
    companion object {
        val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
        private val COMMON_WEAK_PASSWORDS = setOf(
            "password123!", "admin12345!", "qwerty12345!", "letmein12345!",
            "welcome12345!", "123456789abc!", "password1234!", "admin1234567!",
        )
    }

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

    fun requestStaffEmailOtp(email: String) {
        val normalized = EmailNormalizer.normalize(email)
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL_STAFF)
        emailSender.sendEmail(normalized, "Qleex: код для входа (staff)", "Ваш код: ${issue.code}")
        meterRegistry.counter("otp.requests", "type", "EMAIL_STAFF").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to maskIdentifier(normalized))))
    }

    @Transactional
    fun verifyEmailOtp(dto: EmailOtpVerifyDto, context: AccountContext = AccountContext.CLIENT): TokenResponseDto =
        verifyOtpAndIssueTokens(EmailNormalizer.normalize(dto.email), dto.code, dto.deviceId, OtpType.EMAIL, AuthProvider.EMAIL, context)

    /**
     * Staff login by email + password.
     * Finds user across ANY accountContext. Does NOT create accounts.
     * All failure paths return generic BadCredentialsException for enumeration resistance.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLogin(email: String, password: String, deviceId: String?): TokenResponseDto {
        val normalized = EmailNormalizer.normalize(email)
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, normalized)
        // Reload with pessimistic lock to prevent race conditions on failed attempt counter
        val user = identity?.user?.id?.let { userRepository.findByIdForUpdate(it) }

        if (user == null || user.passwordHash == null) {
            auditService.log(action = "STAFF_LOGIN_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "reason" to "not_found")))
            throw BadCredentialsException("Invalid email or password")
        }

        if (user.status in BLOCKED_STATUSES) {
            auditService.log(action = "STAFF_LOGIN_BLOCKED_STATUS", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "status" to user.status.name)))
            throw BadCredentialsException("Invalid email or password")
        }

        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) {
            auditService.log(action = "STAFF_LOGIN_BLOCKED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "reason" to "locked")))
            throw BadCredentialsException("Invalid email or password")
        }

        if (!passwordEncoder.matches(password, user.passwordHash)) {
            user.failedLoginAttempts++
            if (user.failedLoginAttempts >= staffAuthProperties.maxFailedAttempts) {
                user.lockedUntil = Instant.now(clock).plusSeconds(staffAuthProperties.lockoutDurationMinutes * 60)
                auditService.log(action = "STAFF_ACCOUNT_LOCKED", actorId = user.id, entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "attempts" to user.failedLoginAttempts)))
            }
            userRepository.save(user)
            auditService.log(action = "STAFF_LOGIN_FAILED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "reason" to "bad_password")))
            throw BadCredentialsException("Invalid email or password")
        }

        if (!user.role.isStaff) {
            auditService.log(action = "STAFF_LOGIN_DENIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "role" to user.role.name)))
            throw BadCredentialsException("Invalid email or password")
        }

        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)

        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff", "true").increment()
        auditService.log(action = "STAFF_LOGIN", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "role" to user.role.name)))

        return generateTokens(user, deviceId)
    }

    /**
     * Staff login by email OTP (alternative to password).
     * Same rules: finds across any accountContext, requires staff role, does NOT create accounts.
     * Order: lookup → status → lockout → OTP verify → role check → success.
     * Lockout is checked BEFORE OTP consumption to prevent wasting OTPs on locked accounts.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffEmailOtpLogin(email: String, code: String, deviceId: String?): TokenResponseDto {
        val normalized = EmailNormalizer.normalize(email)

        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, normalized)
        val user = identity?.user?.id?.let { userRepository.findByIdForUpdate(it) }

        if (user == null) {
            // Consume OTP attempt to avoid leaking email existence through OTP state
            otpCodeService.verify(normalized, OtpType.EMAIL_STAFF, code)
            throw BadCredentialsException("Invalid email or code")
        }

        if (user.status in BLOCKED_STATUSES) {
            // Consume OTP attempt and match the timing of the not-found path so an attacker
            // cannot distinguish blocked staff accounts from non-existent ones via latency.
            otpCodeService.verify(normalized, OtpType.EMAIL_STAFF, code)
            auditService.log(action = "STAFF_LOGIN_BLOCKED_STATUS", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "status" to user.status.name)))
            throw BadCredentialsException("Invalid email or code")
        }

        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) {
            auditService.log(action = "STAFF_LOGIN_BLOCKED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "reason" to "locked")))
            throw BadCredentialsException("Invalid email or code")
        }

        if (!otpCodeService.verify(normalized, OtpType.EMAIL_STAFF, code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to maskIdentifier(normalized))))
            throw BadCredentialsException("Invalid email or code")
        }

        if (!user.role.isStaff) {
            auditService.log(action = "STAFF_LOGIN_DENIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "role" to user.role.name)))
            throw BadCredentialsException("Invalid email or code")
        }

        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)

        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff_otp", "true").increment()
        auditService.log(action = "STAFF_OTP_LOGIN", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "role" to user.role.name)))

        return generateTokens(user, deviceId)
    }

    /**
     * Set password for a staff user (called by SUPER_ADMIN via admin endpoint).
     */
    @Transactional
    fun setStaffPassword(userId: UUID, rawPassword: String) {
        val user = userRepository.findById(userId).orElseThrow { NotFoundException("Пользователь не найден") }

        if (!user.role.isStaff) {
            throw BusinessRuleException("Пароль можно установить только для сотрудников")
        }

        val length = rawPassword.length
        if (length < staffAuthProperties.passwordMinLength || length > staffAuthProperties.passwordMaxLength) {
            throw BusinessRuleException(
                "Пароль должен быть от ${staffAuthProperties.passwordMinLength} до ${staffAuthProperties.passwordMaxLength} символов"
            )
        }
        if (!rawPassword.any { it.isDigit() } || !rawPassword.any { it.isLetter() }) {
            throw BusinessRuleException("Пароль должен содержать буквы и цифры")
        }
        if (!rawPassword.any { !it.isLetterOrDigit() }) {
            throw BusinessRuleException("Пароль должен содержать хотя бы один спецсимвол")
        }
        if (rawPassword.lowercase() in COMMON_WEAK_PASSWORDS) {
            throw BusinessRuleException("Этот пароль слишком распространён, выберите другой")
        }

        user.passwordHash = passwordEncoder.encode(rawPassword)
        user.passwordChangedAt = Instant.now(clock)
        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)
        // Audit is handled by AdminController via adminAuditService.logDangerousAction with correct actor
    }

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
        if (user.status in BLOCKED_STATUSES) throw BadCredentialsException("Authentication failed")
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
        // Revoke all refresh tokens AND invalidate outstanding access tokens (via per-user
        // not-before cutoff in Redis) to force immediate re-authentication on all devices.
        if (refreshToken == null) {
            val compromisedUserId = refreshTokenReuseService.checkReuse(tokenHash)
            if (compromisedUserId != null) {
                refreshTokenRepository.deleteAllByUserId(compromisedUserId)
                accessTokenBlocklistService.revokeAllBefore(compromisedUserId)
                auditService.log(
                    action = "REFRESH_TOKEN_REUSE_DETECTED",
                    actorId = compromisedUserId,
                    entityType = "AUTH",
                )
            }
            throw BadCredentialsException("Invalid refresh token")
        }

        if (refreshToken.expiresAt.isBefore(Instant.now(clock))) {
            refreshTokenRepository.delete(refreshToken)
            throw BadCredentialsException("Refresh token expired")
        }

        val user = refreshToken.user

        // Device binding: when the token was originally bound to a device, enforce it.
        // (a) Legacy tokens without deviceId remain refreshable (backwards compat).
        // (b) If token was bound but request omits deviceId — reject (prevents theft bypass).
        // (c) If token was bound and request presents a different deviceId — reject.
        if (refreshToken.deviceId != null) {
            if (dto.deviceId == null) {
                refreshTokenRepository.delete(refreshToken)
                auditService.log(action = "REFRESH_DEVICE_MISSING", actorId = user.id, entityType = "AUTH")
                throw BadCredentialsException("Device binding required")
            }
            if (refreshToken.deviceId != dto.deviceId) {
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

        // Race with a concurrent auth request for the same (provider, providerUserId, context)
        // is prevented by the uq_identity_provider_userid_context UNIQUE constraint — the loser
        // sees a DataIntegrityViolationException and the client can retry. No duplicate user
        // rows are created. The paths that reach here (OTP verify, Telegram initData, OAuth)
        // are idempotent on retry.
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

    /**
     * Login-only: find existing user by provider+identifier across ANY accountContext.
     * Used for admin/support login where the user may have been created as CLIENT or MASTER.
     * Does NOT create new accounts — returns null if user not found.
     */
    fun findExistingUserAnyContext(
        provider: AuthProvider,
        providerUserId: String,
    ): User? {
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(provider, providerUserId)
        return identity?.user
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

    private val secureRandom = java.security.SecureRandom()

    fun generateRawToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun saveRefreshToken(user: User, rawToken: String, deviceId: String?) {
        refreshTokenRepository.save(
            RefreshToken(
                user = user,
                tokenHash = hashToken(rawToken),
                deviceId = deviceId,
                expiresAt = Instant.now(clock).plusMillis(refreshTokenExpiration),
            ),
        )
    }

    // Audit-log mask: the result is persisted in audit_events.metadata and read by
    // support/admin. Keep enough to distinguish identifier TYPE (phone vs email) but
    // not enough to re-identify a user — the prior "+799***67" shape leaked 4 prefix
    // + 2 suffix digits, which is enough to correlate against a known MSISDN.
    //
    // F18 — DO NOT change the masking format without a chain-rebuild plan.
    // The metadata produced here is hashed into the audit chain by the V25
    // trigger via `canonical_audit_payload(metadata::text)`. Once a row is
    // committed, its metadata bytes are immutable — any code path that
    // re-serialises an audit row's metadata through a different masker and
    // writes it back will trigger a spurious tamper alert in
    // AuditHashVerifier. Sentry/log-pipeline scrubbers (LogPiiMasker) are
    // free to evolve independently because logs are not chained.
    private fun maskIdentifier(id: String): String = when {
        id.startsWith("+") -> id.take(2) + "***" // e.g. "+79991234567" → "+7***"
        id.contains("@") -> {
            val domain = id.substringAfter("@")
            val maskedDomain = if (domain.length > 4) domain.take(2) + "***" else "***"
            id.take(2) + "***@" + maskedDomain
        }
        else -> "***"
    }

    private fun hashToken(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(token.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }
}
