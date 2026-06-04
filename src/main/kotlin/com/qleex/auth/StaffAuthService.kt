package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.staff.StaffOtpPendingPayload
import com.qleex.auth.staff.StaffPasswordPolicy
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.security.HmacTokenService
import com.qleex.common.security.HmacTokenVerifyResult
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
    private val refreshTokenRepository: com.qleex.users.repository.RefreshTokenRepository,
    private val otpCodeService: OtpCodeService,
    private val otpSendService: OtpSendService,
    private val staffOtpPendingTokenService: HmacTokenService<StaffOtpPendingPayload>,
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
        private val secureRandom = java.security.SecureRandom()
        private val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
    }

    /**
     * NEW staff login — STEP 1: email + password. On success, send the EMAIL_STAFF OTP and
     * return a pre-auth token that step 2 requires (so OTP-alone can never mint tokens).
     * Enforces the EMAIL identity is **verified**. All failure paths return the same generic
     * BadCredentialsException (enumeration-safe) and reveal NOTHING account-specific (no
     * mustChangePassword here). When OTP is disabled (break-glass), issues tokens directly.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginStep1(email: String, password: String, deviceId: String?, audience: StaffAudience): StaffLoginStep1Result {
        val normalized = EmailNormalizer.normalize(email)
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, normalized)
        val user = identity?.user?.id?.let { userRepository.findByIdForUpdate(it) }

        fun fail(reason: String): Nothing {
            auditService.log(action = "STAFF_LOGIN_FAILED", actorId = user?.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "reason" to reason)))
            throw BadCredentialsException("Invalid email or password")
        }

        if (user == null || user.passwordHash == null) fail("not_found")
        if (user.status in BLOCKED_STATUSES) fail("status")
        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) fail("locked")

        if (!passwordEncoder.matches(password, user.passwordHash)) {
            user.failedLoginAttempts++
            // `lockedUntil == null` is not enough: after a lockout window EXPIRES the stale
            // past timestamp is still non-null until a success clears it, so a never-resetting
            // counter would never re-lock. Treat an expired lock as "unlocked" for re-locking.
            val notCurrentlyLocked = user.lockedUntil == null || user.lockedUntil!!.isBefore(Instant.now(clock))
            val justLocked = notCurrentlyLocked && user.failedLoginAttempts >= staffAuthProperties.maxFailedAttempts
            if (justLocked) {
                user.lockedUntil = Instant.now(clock).plusSeconds(staffAuthProperties.lockoutDurationMinutes * 60)
                auditService.log(action = "STAFF_ACCOUNT_LOCKED", actorId = user.id, entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "attempts" to user.failedLoginAttempts)))
            }
            userRepository.save(user)
            if (justLocked) {
                runCatching {
                    lifecycleEmailService.sendAccountLocked(
                        to = normalized, locale = user.preferredLanguage.toLocale(),
                        lockedUntil = user.lockedUntil!!, recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                    )
                }.onFailure { log.warn("Failed to send account-locked email for userId={}", user.id, it) }
            }
            fail("bad_password")
        }
        if (!user.role.isStaff) fail("not_staff")
        if (identity?.verified != true) fail("unverified")

        // Password is proven here → clear the password-failure counter so step-2 OTP failures
        // start from zero. Without this, prior password failures carry into step 2 and a single
        // wrong OTP could falsely lock the account (a DoS vector). OTP brute-force is still capped
        // independently by OtpCodeService (per-code max attempts + 5-min expiry + send rate-limit),
        // so resetting here does NOT weaken the second factor.
        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)

        // Break-glass: OTP disabled → password-only login.
        if (!staffAuthProperties.otpRequired) {
            meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff", "true").increment()
            auditService.log(action = "STAFF_LOGIN", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized), "role" to user.role.name, "otp" to "disabled")))
            return StaffLoginStep1Result(
                otpRequired = false,
                tokens = tokenIssuance.generateTokens(user, deviceId, AuthProvider.EMAIL, allowStaffEmail = true),
                mustChangePassword = user.mustChangePassword,
            )
        }

        // Send OTP + issue the pre-auth token. Step-2 OTP failures accrue lockout from the
        // freshly-reset counter above (so 5 wrong OTPs lock, independent of password history).
        otpSendService.requestStaffEmailOtp(normalized, audience)
        meterRegistry.counter("auth.staff_otp", "stage", "sent").increment()
        auditService.log(action = "STAFF_LOGIN_OTP_SENT", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized))))
        val payload = StaffOtpPendingPayload(
            userId = user.id!!,
            passwordChangedAtMillis = user.passwordChangedAt?.toEpochMilli() ?: 0L,
            nonce = newNonce(),
            expiresAt = Instant.now(clock).plusSeconds(staffAuthProperties.preAuthTtlSeconds),
        )
        return StaffLoginStep1Result(otpRequired = true, preAuthToken = staffOtpPendingTokenService.issue(payload))
    }

    /**
     * NEW staff login — STEP 2: verify the pre-auth token + the EMAIL_STAFF OTP, then mint
     * tokens. Re-checks user state under a lock; a password change between steps invalidates
     * the pending token. Failed OTP increments the staff lockout counter.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginVerify(preAuthToken: String, code: String, deviceId: String?): StaffLoginVerifyResult {
        val payload = (staffOtpPendingTokenService.verify(preAuthToken) as? HmacTokenVerifyResult.Valid)?.payload
            ?: throw BadCredentialsException("Login session invalid or expired")
        val user = userRepository.findByIdForUpdate(payload.userId)
            ?: throw BadCredentialsException("Login session invalid or expired")

        if (user.status in BLOCKED_STATUSES) throw BadCredentialsException("Authentication failed")
        if (user.lockedUntil != null && user.lockedUntil!!.isAfter(Instant.now(clock))) throw BadCredentialsException("Authentication failed")
        if (!user.role.isStaff) throw BadCredentialsException("Authentication failed")
        // A password change after step 1 invalidates the pending token.
        if ((user.passwordChangedAt?.toEpochMilli() ?: 0L) != payload.passwordChangedAtMillis) {
            throw BadCredentialsException("Login session invalid or expired")
        }
        val email = emailFor(user.id) ?: throw BadCredentialsException("Authentication failed")

        if (!otpCodeService.verify(email, OtpType.EMAIL_STAFF, code)) {
            user.failedLoginAttempts++
            val notCurrentlyLocked = user.lockedUntil == null || user.lockedUntil!!.isBefore(Instant.now(clock))
            if (notCurrentlyLocked && user.failedLoginAttempts >= staffAuthProperties.maxFailedAttempts) {
                user.lockedUntil = Instant.now(clock).plusSeconds(staffAuthProperties.lockoutDurationMinutes * 60)
            }
            userRepository.save(user)
            meterRegistry.counter("auth.staff_otp", "stage", "failed").increment()
            auditService.log(action = "OTP_VERIFY_FAILED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to mask(email))))
            throw BadCredentialsException("Invalid code")
        }

        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)
        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff_2fa", "true").increment()
        meterRegistry.counter("auth.staff_otp", "stage", "verified").increment()
        auditService.log(action = "STAFF_2FA_LOGIN", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("email" to mask(email), "role" to user.role.name)))
        return StaffLoginVerifyResult(
            tokens = tokenIssuance.generateTokens(user, deviceId, AuthProvider.EMAIL, allowStaffEmail = true),
            mustChangePassword = user.mustChangePassword,
        )
    }

    private fun newNonce(): String {
        val b = ByteArray(9)
        secureRandom.nextBytes(b)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)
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

        // Single source of truth — same rules as the self-service change path (StaffPasswordService),
        // so the admin-set and self-change policies can't drift.
        StaffPasswordPolicy.validate(rawPassword, staffAuthProperties)

        user.passwordHash = passwordEncoder.encode(rawPassword)
        user.passwordChangedAt = Instant.now(clock)
        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)
        // Revoke all sessions: an admin-initiated reset is a compromise-response action, so any
        // attacker's existing refresh token must die immediately (the new chained login on the
        // new password is required everywhere). Mirrors changeOwnPassword + changeRole/changeStatus.
        refreshTokenRepository.deleteAllByUserId(userId)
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

/** Step-1 outcome: a pre-auth token (OTP required) OR tokens directly (break-glass, OTP off). */
data class StaffLoginStep1Result(
    val otpRequired: Boolean,
    val preAuthToken: String? = null,
    val tokens: com.qleex.auth.dto.TokenResponseDto? = null,
    val mustChangePassword: Boolean? = null,
)

/** Step-2 outcome: issued tokens + whether the staff member must change a temp password. */
data class StaffLoginVerifyResult(
    val tokens: com.qleex.auth.dto.TokenResponseDto,
    val mustChangePassword: Boolean,
)
