package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Phase C1.5 — extracted from AuthService.
 *
 * Owns staff-only authentication paths: email+password login, email-OTP
 * login, and SUPER_ADMIN-initiated password set. All three:
 *  - Find users across ANY accountContext (no creation — staff accounts
 *    are provisioned out-of-band by SUPER_ADMIN).
 *  - Return generic BadCredentialsException on every failure path for
 *    enumeration resistance.
 *  - Use pessimistic locking (`findByIdForUpdate`) so the failed-attempt
 *    counter doesn't race under concurrent attacks.
 *  - Funnel successful sign-ins through TokenIssuanceService (no
 *    circular dep back to AuthService).
 */
@Service
class StaffAuthService(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val userRepository: UserRepository,
    private val otpCodeService: OtpCodeService,
    private val passwordEncoder: PasswordEncoder,
    private val staffAuthProperties: StaffAuthProperties,
    private val appUrlProperties: AppUrlProperties,
    private val lifecycleEmailService: LifecycleEmailService,
    private val tokenIssuance: TokenIssuanceService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StaffAuthService::class.java)

    companion object {
        private val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
        private val COMMON_WEAK_PASSWORDS = setOf(
            "password123!", "admin12345!", "qwerty12345!", "letmein12345!",
            "welcome12345!", "123456789abc!", "password1234!", "admin1234567!",
        )
    }

    /**
     * Staff login by email + password.
     * Finds user across ANY accountContext. Does NOT create accounts.
     * All failure paths return generic BadCredentialsException for
     * enumeration resistance.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLogin(email: String, password: String, deviceId: String?): TokenResponseDto {
        val normalized = EmailNormalizer.normalize(email)
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, normalized)
        // Reload with pessimistic lock to prevent race conditions on failed attempt counter
        val user = identity?.user?.id?.let { userRepository.findByIdForUpdate(it) }

        if (user == null || user.passwordHash == null) {
            auditService.log(action = "STAFF_LOGIN_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "reason" to "not_found")))
            throw BadCredentialsException("Invalid email or password")
        }

        if (user.status in BLOCKED_STATUSES) {
            auditService.log(action = "STAFF_LOGIN_BLOCKED_STATUS", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "status" to user.status.name)))
            throw BadCredentialsException("Invalid email or password")
        }

        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) {
            auditService.log(action = "STAFF_LOGIN_BLOCKED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "reason" to "locked")))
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
                    metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "attempts" to user.failedLoginAttempts)))
            }
            userRepository.save(user)
            auditService.log(action = "STAFF_LOGIN_FAILED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "reason" to "bad_password")))
            // Best-effort lockout email AFTER save so a Postbox blip can't roll back the lock.
            // Sent only on the transition into locked state — repeated attempts post-lockout
            // don't spam the inbox.
            if (justLocked) {
                try {
                    lifecycleEmailService.sendAccountLocked(
                        to = normalized,
                        locale = user.preferredLanguage.toLocale(),
                        lockedUntil = user.lockedUntil!!,
                        recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                    )
                } catch (e: Exception) {
                    log.warn("Failed to send account-locked email for userId={}", user.id, e)
                }
            }
            throw BadCredentialsException("Invalid email or password")
        }

        if (!user.role.isStaff) {
            auditService.log(action = "STAFF_LOGIN_DENIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "role" to user.role.name)))
            throw BadCredentialsException("Invalid email or password")
        }

        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)

        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff", "true").increment()
        auditService.log(action = "STAFF_LOGIN", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "role" to user.role.name)))

        return tokenIssuance.generateTokens(user, deviceId, AuthProvider.EMAIL)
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
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "status" to user.status.name)))
            throw BadCredentialsException("Invalid email or code")
        }

        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) {
            // Consume the OTP attempt — same reason as the not-found / blocked-status
            // paths above. Skipping consumption here lets a valid leaked code be
            // replayed once the lockout window expires, undoing the lockout's
            // safety purpose. Match the timing of the other paths too.
            otpCodeService.verify(normalized, OtpType.EMAIL_STAFF, code)
            auditService.log(action = "STAFF_LOGIN_BLOCKED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "reason" to "locked")))
            throw BadCredentialsException("Invalid email or code")
        }

        if (!otpCodeService.verify(normalized, OtpType.EMAIL_STAFF, code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to mask(normalized))))
            throw BadCredentialsException("Invalid email or code")
        }

        if (!user.role.isStaff) {
            auditService.log(action = "STAFF_LOGIN_DENIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "role" to user.role.name)))
            throw BadCredentialsException("Invalid email or code")
        }

        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)

        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff_otp", "true").increment()
        auditService.log(action = "STAFF_OTP_LOGIN", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "role" to user.role.name)))

        return tokenIssuance.generateTokens(user, deviceId, AuthProvider.EMAIL)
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
                "Пароль должен быть от ${staffAuthProperties.passwordMinLength} до ${staffAuthProperties.passwordMaxLength} символов",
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
        // the password-change flow. Run after the save so a crash here doesn't leak a
        // credential change without the row.
        emailFor(user.id)?.let { email ->
            try {
                lifecycleEmailService.sendPasswordChanged(
                    to = email,
                    locale = user.preferredLanguage.toLocale(),
                    changedAt = Instant.now(clock),
                    requesterContext = "Admin-initiated reset",
                    recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                )
            } catch (e: Exception) {
                log.warn("Failed to send password-changed email for userId={}", user.id, e)
            }
        }
    }

    /**
     * Look up the email address for [userId] via UserAuthIdentity (provider=EMAIL).
     * Returns null when the user has no verified email identity. Internal helper
     * for the password-changed alert path.
     */
    private fun emailFor(userId: UUID?): String? {
        if (userId == null) return null
        return userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
            ?.providerUserId
    }

    private fun mask(id: String): String = IdentifierMasker.mask(id)
}
