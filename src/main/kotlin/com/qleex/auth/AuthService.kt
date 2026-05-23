package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.AuthVerifyResponseDto
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.RegistrationCompleteDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.registration.AuditActions
import com.qleex.auth.registration.RegistrationOutcome
import com.qleex.auth.registration.RegistrationPendingTokenService
import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.enums.ConsentDecision
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.consent.ConsentService
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalGateService
import com.qleex.legal.LegalRegistrationContext
import com.qleex.notifications.email.NewDeviceLoginEvent
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.notifications.transport.OtpEmailService
import com.qleex.security.ClientIpResolver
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
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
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
    private val otpEmailService: OtpEmailService,
    private val lifecycleEmailService: LifecycleEmailService,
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
    private val appUrlProperties: AppUrlProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val legalGateService: LegalGateService,
    private val legalDocumentService: LegalDocumentService,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val otpCooldownSeconds: Int = 60,
    @Value("\${app.auth.otp.ttl-seconds}") private val otpTtlSeconds: Int = 300,
    // Defaulted-last so existing positional test fixtures stay compatible. PR-10.
    // Direct injection over @Service-bean-via-autowire because we need them at
    // exactly one call site (notifyNewDeviceLoginIfApplicable) and explicit deps
    // are easier to mock + swap than a hidden context lookup.
    private val applicationEventPublisher: ApplicationEventPublisher? = null,
    private val clientIpResolver: ClientIpResolver? = null,
    // Two-stage registration deps — defaulted so existing positional test
    // fixtures continue to compile without modification. Production wiring
    // is via Spring DI; tests that exercise the new flow construct AuthService
    // with explicit values for both.
    private val registrationPendingTokenService: RegistrationPendingTokenService? = null,
    private val authSplitConsentProperties: AuthSplitConsentProperties = AuthSplitConsentProperties(),
) {
    private val log = org.slf4j.LoggerFactory.getLogger(AuthService::class.java)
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
    fun verifyPhoneOtp(
        dto: PhoneOtpVerifyDto,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto = verifyOtpAndIssueTokens(
        PhoneNormalizer.normalize(dto.phone), dto.code, dto.deviceId,
        OtpType.PHONE, AuthProvider.PHONE, context, legalContext,
    )

    fun requestEmailOtp(email: String) {
        val normalized = EmailNormalizer.normalize(email)
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL)
        otpEmailService.sendCode(to = normalized, code = issue.code, staff = false)
        meterRegistry.counter("otp.requests", "type", "EMAIL").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL", "identifier" to maskIdentifier(normalized))))
    }

    fun requestStaffEmailOtp(email: String, audience: StaffAudience = StaffAudience.ADMIN) {
        val normalized = EmailNormalizer.normalize(email)
        val issue = otpCodeService.generate(normalized, OtpType.EMAIL_STAFF)
        // 2026-05-22 Phase C: `audience` picks otp-login-admin vs -support
        // template — derived from the request's Origin/Host in AuthController.
        otpEmailService.sendCode(to = normalized, code = issue.code, staff = true, staffAudience = audience)
        meterRegistry.counter("otp.requests", "type", "EMAIL_STAFF").increment()
        auditService.log(action = "OTP_REQUESTED", entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to maskIdentifier(normalized), "audience" to audience.name)))
    }

    @Transactional
    fun verifyEmailOtp(
        dto: EmailOtpVerifyDto,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto = verifyOtpAndIssueTokens(
        EmailNormalizer.normalize(dto.email), dto.code, dto.deviceId,
        OtpType.EMAIL, AuthProvider.EMAIL, context, legalContext,
    )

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
            // Capture whether THIS attempt is the one that crosses the threshold —
            // only the transition fires the email, subsequent failed attempts on
            // an already-locked account just re-audit STAFF_LOGIN_BLOCKED above.
            val justLocked = user.lockedUntil == null &&
                user.failedLoginAttempts >= staffAuthProperties.maxFailedAttempts
            if (justLocked) {
                user.lockedUntil = Instant.now(clock).plusSeconds(staffAuthProperties.lockoutDurationMinutes * 60)
                auditService.log(action = "STAFF_ACCOUNT_LOCKED", actorId = user.id, entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "attempts" to user.failedLoginAttempts)))
            }
            userRepository.save(user)
            auditService.log(action = "STAFF_LOGIN_FAILED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to maskIdentifier(normalized), "reason" to "bad_password")))
            // Best-effort lockout email AFTER save so a Postbox blip can't roll back the lock.
            // Plan §9.4. Sent only on the transition into locked state — repeated attempts
            // post-lockout don't spam the inbox.
            if (justLocked) {
                try {
                    lifecycleEmailService.sendAccountLocked(
                        to = normalized,
                        locale = user.preferredLanguage.toLocale(),
                        lockedUntil = user.lockedUntil!!,
                        recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                    )
                } catch (e: Exception) {
                    // Pass exception object as the final Logback argument so the
                    // stack trace goes to a structured field rather than being
                    // string-interpolated into the message (where a render-error
                    // message can carry recipient-email substrings).
                    log.warn("Failed to send account-locked email for userId={}", user.id, e)
                }
            }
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

        // Send password-changed security alert. Best-effort — a Postbox blip must not break
        // the password-change flow (the user already saw the success in UI; missing email is
        // a follow-up to investigate, not a transactional failure). Run after the save so a
        // crash here doesn't leak a credential change without the row.
        emailForUser(user.id)?.let { email ->
            try {
                lifecycleEmailService.sendPasswordChanged(
                    to = email,
                    locale = user.preferredLanguage.toLocale(),
                    changedAt = Instant.now(clock),
                    requesterContext = "Admin-initiated reset", // setStaffPassword path — actor is admin, not the user
                    recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                )
            } catch (e: Exception) {
                // Audit-trail in logs only; no business-rule rollback for email send.
                // Pass the exception as the final arg so the stack trace lands in a
                // structured field rather than the message string (consistent with
                // the account-locked path).
                log.warn("Failed to send password-changed email for userId={}", user.id, e)
            }
        }
    }

    /**
     * Look up the email address for [userId] via UserAuthIdentity (provider=EMAIL). Returns
     * null when the user has no verified email identity (phone-OTP-only signups). Used by
     * lifecycle-email sites to short-circuit cleanly when there's no address to send to.
     */
    internal fun emailForUser(userId: UUID?): String? {
        if (userId == null) return null
        return userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId
    }

    private fun verifyOtpAndIssueTokens(
        identifier: String,
        code: String,
        deviceId: String?,
        otpType: OtpType,
        provider: AuthProvider,
        context: AccountContext,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto {
        if (!otpCodeService.verify(identifier, otpType, code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name, "identifier" to maskIdentifier(identifier))))
            throw BadCredentialsException("Invalid OTP code")
        }

        // Branch on RegistrationOutcome — sealed exhaustive. Pending path only
        // fires when `app.auth.split-consent.enabled=true` AND legalContext is
        // null; legacy path (regData bundled) always returns Existing or
        // NewCreated regardless of flag value.
        return when (val outcome = findOrCreateUserOrPending(provider, identifier, context, legalContext)) {
            is RegistrationOutcome.Existing -> issueTokensForUser(
                outcome.user, deviceId, otpType, provider, isNewUser = false,
            )
            is RegistrationOutcome.NewCreated -> issueTokensForUser(
                outcome.user, deviceId, otpType, provider, isNewUser = true,
            )
            is RegistrationOutcome.NewPending -> {
                // No user created yet — OTP_VERIFIED audit row still fires (the
                // OTP itself was legitimately consumed) but we tag it with the
                // pending-handoff so audit-chain readers can correlate.
                auditService.log(
                    action = "OTP_VERIFIED",
                    entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(
                        mapOf("type" to otpType.name, "outcome" to "REGISTRATION_PENDING"),
                    ),
                )
                AuthVerifyResponseDto.pending(outcome.rawToken, outcome.expiresInSeconds)
            }
        }
    }

    /**
     * Common tail for Existing / NewCreated outcomes: status check, audit,
     * refresh-token persistence, new-device notification, response build.
     * Extracted so the two branches above don't duplicate the 20-line block.
     *
     * `emitOtpVerifiedAudit`: emit the `OTP_VERIFIED` audit row. True for the
     * OTP verify paths (phone/email/telegram-init/google/apple). False when
     * called from `completePendingRegistration` — at /complete time the OTP
     * was already audited at verify time (the audit row was emitted with
     * `outcome=REGISTRATION_PENDING`), and the completion writes its own
     * `REGISTRATION_PENDING_COMPLETED` row with the correct provider.
     * Emitting a second OTP_VERIFIED here with `type: EMAIL` hardcoded would
     * mis-attribute the provider for phone/telegram/oauth completions.
     */
    private fun issueTokensForUser(
        user: User,
        deviceId: String?,
        otpType: OtpType?,
        provider: AuthProvider,
        isNewUser: Boolean,
        emitOtpVerifiedAudit: Boolean = true,
    ): AuthVerifyResponseDto {
        if (user.status in BLOCKED_STATUSES) throw BadCredentialsException("Authentication failed")
        meterRegistry.counter("auth.logins", "provider", provider.name).increment()
        if (emitOtpVerifiedAudit && otpType != null) {
            auditService.log(action = "OTP_VERIFIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name)))
        }

        val rawRefreshToken = generateRawToken()
        saveRefreshToken(user, rawRefreshToken, deviceId)

        // PR-10 — fire the new-device security email (async). Captures IP / UA /
        // geoname header from the current request via Spring's RequestContextHolder
        // so background callers (none today, but defensive against future cron-
        // initiated logins) get nulls and the notifier degrades gracefully.
        // Notifier itself does the count check + skip-fast for users without a
        // verified email; here we just hand it the context.
        notifyNewDeviceLoginIfApplicable(user, deviceId)

        val tokens = TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
        // Server-driven next-step hint: new users → name step (collect display
        // name + demographics); existing users → home.
        val next = if (isNewUser) AuthVerifyResponseDto.NEXT_NAME else AuthVerifyResponseDto.NEXT_HOME
        return AuthVerifyResponseDto.authenticated(tokens, next)
    }

    /**
     * Publishes [NewDeviceLoginEvent]; the listener is annotated
     * `@TransactionalEventListener(AFTER_COMMIT)` so:
     *  - the count(refresh_tokens) query inside the listener sees the
     *    just-saved RT row (running it inside the open tx would race against
     *    READ_COMMITTED visibility and the query would return 0 → silent miss),
     *  - a rolled-back tx silently drops the event (no ghost security alert
     *    for a login that didn't actually commit).
     *
     * Request-context capture (IP / UA / geoname header) happens HERE on the
     * request thread because the request lifecycle ends before the AFTER_COMMIT
     * listener fires. ClientIpResolver is used (NOT request.remoteAddr) so
     * X-Forwarded-For from nginx is honoured — without it every prod email
     * would show "IP: 127.0.0.1".
     */
    private fun notifyNewDeviceLoginIfApplicable(user: User, deviceId: String?) {
        val publisher = applicationEventPublisher ?: return
        try {
            val attrs = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes
            val request = attrs?.request
            val clientIp = request?.let { clientIpResolver?.resolve(it) }
            val userAgent = request?.getHeader("User-Agent")
            val geonameHeader = request?.getHeader(GeoIpResolver.GEONAME_HEADER)?.toLongOrNull()
            publisher.publishEvent(NewDeviceLoginEvent(user, deviceId, clientIp, userAgent, geonameHeader))
        } catch (e: Exception) {
            // Belt-and-braces — capture phase mustn't break the auth response.
            // Listener's own try/catch handles SES errors.
            log.warn("notifyNewDeviceLoginIfApplicable: dispatch failed; auth response unaffected. cause={}", e.message)
        }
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

        // The uq_identity_provider_userid_context UNIQUE constraint races two concurrent
        // first-time auth requests (e.g. user double-taps the Telegram deep-link). The
        // winning thread commits its INSERTs; the loser surfaces DataIntegrityViolationException.
        // We translate it into a retryable BusinessRuleException so GlobalExceptionHandler
        // returns 409, not 500. The @Transactional rollback discards the loser's orphan
        // User row, and the client's retry hits the existingIdentity != null fast path.
        val user = userRepository.save(User(role = context.toRole(), accountContext = context))
        try {
            userAuthIdentityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = provider,
                    providerUserId = providerUserId,
                    verified = true,
                    accountContext = context,
                ),
            )
        } catch (ex: org.springframework.dao.DataIntegrityViolationException) {
            log.info(
                "findOrCreateUser race: another request created the identity first " +
                    "(provider={}, context={}); rolling back orphan user save and surfacing as 409 retry.",
                provider, context,
            )
            throw BusinessRuleException(
                "Параллельный запрос — повторите попытку",
                ErrorCode.CONCURRENT_MODIFICATION,
            )
        }
        auditService.log(action = "USER_REGISTERED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("provider" to provider.name, "context" to context.name)))
        return Pair(user, true)
    }

    /**
     * Wrapper around [findOrCreateUser] that enforces the legal-document
     * acceptance gate (Guardrail 1). When this call results in a brand-new
     * user (`isNewUser=true`):
     *   1. [LegalGateService.assertAcceptanceComplete] validates the
     *      mandatory acceptance set + 18+ self-declaration; throws
     *      [BusinessRuleException] with a precise reason on any defect.
     *   2. Demographics from the [LegalRegistrationContext] are persisted
     *      on the freshly-saved user (gender / birthDate / immutable
     *      ageDeclaredAt timestamp).
     *   3. [LegalDocumentService.recordAcceptance] writes one immutable
     *      `user_legal_acceptances` row per accepted document with the
     *      full audit trail (Guardrail 2: ip / ua / requestId).
     *
     * Returning users (existing identity) skip the gate — re-acceptance
     * for outdated versions is handled separately via the Sprint 4
     * re-acceptance modal.
     *
     * Code paths that legitimately must NOT register users (admin seed,
     * test fixtures) keep using the bare [findOrCreateUser] which has
     * no legal gate. The six first-time-create code paths (phone-verify,
     * email-verify, telegram-initData, telegram-deep-link, google,
     * apple) all route through THIS method.
     */
    @Transactional
    fun findOrCreateUserWithLegalGate(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext?,
    ): Pair<User, Boolean> {
        val (user, isNewUser) = findOrCreateUser(provider, providerUserId, context)
        if (!isNewUser) return Pair(user, false)

        val ctx = legalContext
            ?: throw BusinessRuleException(
                "Регистрация требует принятия пользовательского соглашения и согласия на обработку ПДн",
            )

        // Gate: throws on any defect (missing mandatory type, ageDeclared=false,
        // birthDate < 18, document ID mismatch). Returns the resolved doc list
        // so the recorder doesn't have to re-fetch — closes the race window
        // where a doc could be deprecated between gate and recorder reads.
        val resolvedDocs = legalGateService.assertAcceptanceComplete(
            acceptedDocumentIds = ctx.acceptedDocumentIds,
            ageDeclared = ctx.ageDeclared,
            birthDate = ctx.birthDate,
            locale = ctx.locale,
        )

        // Demographics persistence (V39 user fields).
        ctx.gender?.let { user.gender = it }
        ctx.birthDate?.let { user.birthDate = it }
        // age_declared_at: timestamp of the binding 18+ declaration. Immutable
        // post-set — see WhoamiController.updateMe which never touches it.
        user.ageDeclaredAt = Instant.now(clock)
        userRepository.save(user)

        // Atomic acceptance record + per-document audit event. Pass the gate's
        // pre-resolved doc list so this stays in lockstep with what the gate
        // validated.
        legalDocumentService.recordAcceptanceForDocs(
            userId = user.id!!,
            docs = resolvedDocs,
            request = ctx.request,
        )

        // Welcome email — only when this signup gave us an email address. Phone-OTP signups
        // typically arrive without an email and a welcome can land later when the user adds
        // one in settings (separate flow, not yet implemented). Skip silently if no email.
        // Best-effort: a Postbox blip must not block account creation.
        if (provider == AuthProvider.EMAIL && context == AccountContext.CLIENT) {
            try {
                lifecycleEmailService.sendWelcome(
                    to = providerUserId,
                    locale = user.preferredLanguage.toLocale(),
                    userDisplayName = user.name ?: "",
                    catalogUrl = appUrlProperties.clientUrl("/masters"),
                )
            } catch (e: Exception) {
                org.slf4j.LoggerFactory.getLogger(AuthService::class.java)
                    .warn("Failed to send welcome email for new userId={}: {}", user.id, e.message)
            }
        }

        return Pair(user, true)
    }

    /**
     * Non-throwing variant of [findOrCreateUserWithLegalGate]. Returns a
     * [RegistrationOutcome] sealed value:
     *
     *  - **Existing**: identity row found, no creation needed.
     *  - **NewCreated**: identity row absent AND [legalContext] present → user
     *    created via the legacy strict path (legal docs validated, V25 chain
     *    row written, welcome-email sent for EMAIL+CLIENT).
     *  - **NewPending**: identity row absent AND [legalContext] null AND
     *    `app.auth.split-consent.enabled=true` → opaque pending-token issued
     *    via [RegistrationPendingTokenService.issue]. The caller (verify
     *    method) returns this raw token to the client; client POSTs back to
     *    `/auth/registration/complete` with the full legal-acceptance bundle.
     *
     * When the split-consent flag is **false** and legalContext is null, this
     * delegates to [findOrCreateUserWithLegalGate], which throws — preserving
     * the legacy behaviour for clients that haven't migrated to the new flow.
     *
     * All paths execute in the caller's transaction (REQUIRED) so OTP consume
     * + audit row + outcome computation are atomic — no audit-chain hole if
     * any step fails.
     */
    @Transactional
    fun findOrCreateUserOrPending(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext?,
    ): RegistrationOutcome {
        // Use the accountContext-aware lookup (matches what
        // findOrCreateUserWithLegalGate uses internally) so we don't false-
        // positive an existing identity from a different context.
        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(provider, providerUserId, context)
        if (existingIdentity != null) {
            return RegistrationOutcome.Existing(existingIdentity.user)
        }

        return if (authSplitConsentProperties.enabled && legalContext == null && registrationPendingTokenService != null) {
            // Two-stage path — issue pending token; user not created yet.
            registrationPendingTokenService.issue(provider, providerUserId, context)
        } else {
            // Legacy strict path — either legalContext present (user gets created)
            // OR legalContext null with flag off (findOrCreateUserWithLegalGate
            // throws BusinessRuleException). The throw is the legacy guard; if a
            // test mock bypasses the throw, treat the returned user as NewCreated.
            val (user, _) = findOrCreateUserWithLegalGate(provider, providerUserId, context, legalContext)
            RegistrationOutcome.NewCreated(user)
        }
    }

    /**
     * Stage 2 of the two-stage registration flow — consumes a pending token
     * issued by a prior verify call and creates the user via the legacy strict
     * path (legal docs validated, V25 chain row, welcome-email).
     *
     * Marketing consent is captured **in the same transaction** as user
     * creation (plan AD-8): no fire-and-forget POST, no drift between auth
     * state and consent state.
     *
     * Endpoint: `POST /api/v1/auth/registration/complete` (see [AuthController]).
     */
    @Transactional
    fun completePendingRegistration(
        dto: RegistrationCompleteDto,
        ip: String?,
        ua: String?,
        request: jakarta.servlet.http.HttpServletRequest? = null,
    ): AuthVerifyResponseDto {
        val pendingService = registrationPendingTokenService
            ?: throw BusinessRuleException(
                "Two-stage registration is not configured on this instance.",
                ErrorCode.REGISTRATION_PENDING_INVALID,
            )

        val startedAt = Instant.now(clock)

        // (1) Consume — single-use; throws REGISTRATION_PENDING_INVALID / EXPIRED.
        val validated = pendingService.consume(dto.pendingToken)

        // (2) Build LegalRegistrationContext from the request body and run the
        //     legacy strict path. This throws (BusinessRuleException) if the
        //     acceptances are incomplete — that's the desired affirmative-act
        //     enforcement for ст.9 of 152-ФЗ.
        val legalCtx = LegalRegistrationContext(
            acceptedDocumentIds = dto.registrationData.acceptances.orEmpty(),
            ageDeclared = dto.registrationData.ageDeclared ?: false,
            birthDate = dto.registrationData.birthDate,
            gender = dto.registrationData.gender,
            // Pass the real request so `legalDocumentService.recordAcceptanceForDocs`
            // writes IP + UA into `user_legal_acceptances` — the evidentiary
            // record for 152-ФЗ ст.9 affirmative consent (Guardrail 2 audit
            // trail). Null-fallback supported in tests that don't have a real
            // servlet context.
            request = request,
        )
        val (user, _) = try {
            findOrCreateUserWithLegalGate(
                validated.provider, validated.providerUserId, validated.accountContext, legalCtx,
            )
        } catch (ex: BusinessRuleException) {
            // Legal-gate rejection at /complete — likely incomplete legal-acceptance
            // bundle. Bump a counter so ops can alert on >5/min rate (humans don't
            // legitimately retry /complete with different bundles; a spike signals
            // either UX regression upstream or token-validation-bypass probing).
            // Counter (Micrometer) is non-transactional so it survives the outer
            // @Transactional rollback. Warn-log carries the masked identifier for
            // forensic correlation without persisting a chained audit row (that
            // would also roll back). The pending token is preserved as "consumed"
            // because consume() ran in the same tx — that rollback restores it,
            // so the user can retry /complete with a corrected bundle within the
            // remaining TTL.
            meterRegistry.counter(
                "auth.registration.complete.legal_gate_rejected",
                "provider", validated.provider.name,
                "code", ex.errorCode?.name ?: "BUSINESS_RULE",
            ).increment()
            log.warn(
                "completePendingRegistration: legal-gate rejected provider={} maskedId={} code={}: {}",
                validated.provider, maskIdentifier(validated.providerUserId), ex.errorCode, ex.message,
            )
            throw ex
        }

        // (3) Marketing consent — same transaction. Default-no per 38-ФЗ.
        if (dto.marketingOptIn) {
            val deviceKey = dto.deviceId ?: "user:${user.id}"   // per-user sentinel when no device available
            consentService.updatePreferences(
                deviceId = deviceKey,
                userId = user.id,
                dto = UpdateConsentDto(marketing = ConsentDecision.GRANTED),
                ip = ip,
                ua = ua,
            )
        }

        // (4) Audit + metric.
        val durationMs = Instant.now(clock).toEpochMilli() - startedAt.toEpochMilli()
        auditService.log(
            action = AuditActions.REGISTRATION_PENDING_COMPLETED,
            actorId = user.id,
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "provider" to validated.provider.name,
                    "isNewUser" to true,
                    "durationMs" to durationMs,
                    "marketingOptIn" to dto.marketingOptIn,
                ),
            ),
        )
        meterRegistry.counter(
            "auth.registration.pending.completed", "provider", validated.provider.name,
        ).increment()

        // (5) Issue real tokens. notifyNewDeviceLogin fires inside.
        //     `emitOtpVerifiedAudit = false` — OTP_VERIFIED was already
        //     emitted at verify time (with outcome=REGISTRATION_PENDING).
        //     A second emission here with hardcoded otpType would
        //     mis-attribute provider for phone/telegram/oauth completions.
        return issueTokensForUser(
            user, dto.deviceId,
            otpType = null,
            provider = validated.provider,
            isNewUser = true,
            emitOtpVerifiedAudit = false,
        )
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
