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
import com.qleex.users.entity.User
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
    private val staffMfaService: com.qleex.auth.mfa.StaffMfaService,
    private val breachedPasswordChecker: com.qleex.auth.staff.BreachedPasswordChecker,
) {
    private val log = LoggerFactory.getLogger(StaffAuthService::class.java)

    companion object {
        private val secureRandom = java.security.SecureRandom()
        private val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
    }

    // Throwaway hash produced by the real encoder (guaranteed valid + same cost) —
    // compared against on the unknown-email branch so that path does the same BCrypt
    // work as a real wrong-password attempt (timing-oracle mitigation). Matches no
    // real password (random secret). Computed once, lazily.
    private val dummyPasswordHash: String by lazy {
        requireNotNull(passwordEncoder.encode(java.util.UUID.randomUUID().toString()))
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

        if (user == null || user.passwordHash == null) {
            // Equalise response time with the real-account wrong-password path
            // (BCrypt cost 12 ~ 200-300ms) so an unauthenticated probe can't
            // enumerate staff emails via a timing oracle. Rate-limit + captcha
            // already gate this; this closes the measurable delta.
            passwordEncoder.matches(password, dummyPasswordHash)
            fail("not_found")
        }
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
                        // Аудитория по роли: без неё сотруднику уходил КЛИЕНТСКИЙ шаблон,
                        // хотя account-locked-admin / -support существуют (аудит 2026-08-01).
                        audience = StaffAudience.fromRole(user.role),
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
                userId = user.id,
            )
        }

        // Sticky method policy: an enrolled passkey ⇒ WEBAUTHN (phishing-resistant); otherwise
        // email-OTP is the base method. Resolved server-side; the FE just follows mfaMethod.
        val method = if (staffMfaService.isEnrolled(user.id!!)) {
            StaffOtpPendingPayload.METHOD_WEBAUTHN
        } else {
            StaffOtpPendingPayload.METHOD_EMAIL_OTP
        }
        // Only send the OTP email for the EMAIL_OTP path — never mint a live OTP in a mailbox
        // during a passkey login. Step-2 failures (OTP or assertion) accrue lockout from the
        // freshly-reset counter above.
        if (method == StaffOtpPendingPayload.METHOD_EMAIL_OTP) {
            otpSendService.requestStaffEmailOtp(normalized, audience)
            meterRegistry.counter("auth.staff_otp", "stage", "sent").increment()
            auditService.log(action = "STAFF_LOGIN_OTP_SENT", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("email" to mask(normalized))))
        }
        val payload = StaffOtpPendingPayload(
            userId = user.id!!,
            passwordChangedAtMillis = user.passwordChangedAt?.toEpochMilli() ?: 0L,
            nonce = newNonce(),
            mfaMethod = method,
            // Bind step 2 to the exact email identity we matched + mailed the OTP to. `identity` is
            // non-null + verified here (guarded above); generate keyed the OTP on its providerUserId.
            emailIdentityId = requireNotNull(identity.id) { "matched email identity has no id" },
            expiresAt = Instant.now(clock).plusSeconds(staffAuthProperties.preAuthTtlSeconds),
        )
        return StaffLoginStep1Result(
            otpRequired = true,
            preAuthToken = staffOtpPendingTokenService.issue(payload),
            mfaMethod = method,
        )
    }

    /** Verify the pre-auth token + reload the user under a lock + re-check status/role/pwd-binding.
     *  Returns the reloaded user alongside the verified payload (the OTP path needs `emailIdentityId`). */
    private fun verifyPreAuthAndLoad(preAuthToken: String): Pair<User, StaffOtpPendingPayload> {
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
        return user to payload
    }

    /**
     * Resolve the email the step-2 OTP must be verified against — the SAME address step 1 mailed it
     * to, identified by [StaffOtpPendingPayload.emailIdentityId]. This is the fix for the admin/
     * support "код неверный": the old path re-derived the email via the first verified EMAIL identity
     * (`firstOrNull`, no ordering), so an account with >1 verified email could verify against the
     * wrong address while the client/master flow (which keys both ends on the typed email) worked.
     * Fail-closed: the identity must still exist, belong to this user, and be a verified EMAIL one.
     */
    private fun resolveOtpEmail(user: User, payload: StaffOtpPendingPayload): String {
        val identity = userAuthIdentityRepository.findById(payload.emailIdentityId).orElse(null)
            ?: throw BadCredentialsException("Authentication failed")
        if (identity.user.id != user.id || identity.provider != AuthProvider.EMAIL || !identity.verified) {
            throw BadCredentialsException("Authentication failed")
        }
        return identity.providerUserId
    }

    /** Failed 2nd factor → bump the staff lockout counter (lock on threshold). */
    private fun accrueLockout(user: User) {
        user.failedLoginAttempts++
        val notCurrentlyLocked = user.lockedUntil == null || user.lockedUntil!!.isBefore(Instant.now(clock))
        if (notCurrentlyLocked && user.failedLoginAttempts >= staffAuthProperties.maxFailedAttempts) {
            user.lockedUntil = Instant.now(clock).plusSeconds(staffAuthProperties.lockoutDurationMinutes * 60)
        }
        userRepository.save(user)
    }

    /** Shared success tail: reset lockout + mint tokens via the dedicated staff-EMAIL path. */
    private fun completeLogin(user: User, deviceId: String?, auditAction: String, meta: Map<String, Any?>): StaffLoginVerifyResult {
        user.failedLoginAttempts = 0
        user.lockedUntil = null
        userRepository.save(user)
        auditService.log(action = auditAction, actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(meta))
        return StaffLoginVerifyResult(
            tokens = tokenIssuance.generateTokens(user, deviceId, AuthProvider.EMAIL, allowStaffEmail = true),
            mustChangePassword = user.mustChangePassword,
            userId = requireNotNull(user.id),
        )
    }

    /**
     * STEP 2 (email-OTP). Sticky-policy guard: an enrolled (passkey) staff member may NOT use
     * email-OTP unless the break-glass flag is on — defeats a method-downgrade phish.
     */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginVerify(preAuthToken: String, code: String, deviceId: String?): StaffLoginVerifyResult {
        val (user, payload) = verifyPreAuthAndLoad(preAuthToken)
        if (staffMfaService.isEnrolled(user.id!!) && !staffAuthProperties.allowOtpFallback) {
            auditService.log(action = "STAFF_OTP_BLOCKED_ENROLLED", actorId = user.id, entityType = "AUTH")
            throw BadCredentialsException("MFA_METHOD_NOT_ALLOWED")
        }
        // Verify against the address the OTP was actually mailed to (step-1 identity), not an
        // arbitrary verified email — see resolveOtpEmail. Keeps generate/verify identifiers identical.
        val email = resolveOtpEmail(user, payload)
        if (!otpCodeService.verify(email, OtpType.EMAIL_STAFF, code)) {
            accrueLockout(user)
            meterRegistry.counter("auth.staff_otp", "stage", "failed").increment()
            auditService.log(action = "OTP_VERIFY_FAILED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to "EMAIL_STAFF", "identifier" to mask(email))))
            throw BadCredentialsException("Invalid code")
        }
        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff_2fa", "true").increment()
        meterRegistry.counter("auth.staff_otp", "stage", "verified").increment()
        return completeLogin(user, deviceId, "STAFF_2FA_LOGIN", mapOf("email" to mask(email), "role" to user.role.name, "factor" to "otp"))
    }

    /** STEP 2 (WebAuthn) — options: verify the pre-auth token, then issue an assertion challenge. */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginWebauthnOptions(preAuthToken: String): String {
        val (user, _) = verifyPreAuthAndLoad(preAuthToken)
        return staffMfaService.startAssertion(user.id!!)
    }

    /** STEP 2 (WebAuthn) — verify the passkey assertion, then mint tokens. */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginWebauthnVerify(preAuthToken: String, assertionJson: String, deviceId: String?): StaffLoginVerifyResult {
        val (user, _) = verifyPreAuthAndLoad(preAuthToken)
        if (!staffMfaService.isEnrolled(user.id!!)) throw BadCredentialsException("Authentication failed")
        try {
            staffMfaService.finishAssertion(user.id!!, assertionJson)
        } catch (e: BadCredentialsException) {
            accrueLockout(user)
            throw e
        }
        meterRegistry.counter("auth.logins", "provider", "EMAIL", "staff_2fa", "true").increment()
        return completeLogin(user, deviceId, "STAFF_2FA_WEBAUTHN_LOGIN", mapOf("role" to user.role.name, "factor" to "webauthn"))
    }

    /** STEP 2 (recovery code) — single-use; forces re-enrollment + alerts the owner. */
    @Transactional(noRollbackFor = [BadCredentialsException::class])
    fun staffLoginRecovery(preAuthToken: String, recoveryCode: String, deviceId: String?): StaffLoginVerifyResult {
        val (user, _) = verifyPreAuthAndLoad(preAuthToken)
        if (!staffMfaService.consumeRecoveryCode(user.id!!, recoveryCode)) {
            accrueLockout(user)
            auditService.log(action = "STAFF_RECOVERY_CODE_FAILED", actorId = user.id, entityType = "AUTH")
            throw BadCredentialsException("Invalid recovery code")
        }
        user.mustReenrollMfa = true // lost-device: prompt a fresh passkey on next visit
        // Best-effort security alert — a recovery login is a notable event (owner + security team).
        emailFor(user.id)?.let { email ->
            runCatching {
                lifecycleEmailService.sendPasswordChanged(
                    to = email, locale = user.preferredLanguage.toLocale(), changedAt = Instant.now(clock),
                    requesterContext = "Recovery-code sign-in", recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                    audience = StaffAudience.fromRole(user.role),
                )
            }.onFailure { log.warn("Failed to send recovery-login alert for userId={}", user.id, it) }
        }
        return completeLogin(user, deviceId, "STAFF_RECOVERY_CODE_USED", mapOf("role" to user.role.name, "factor" to "recovery"))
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
        breachedPasswordChecker.check(rawPassword) // Phase 3c — reject known-breached (fail-open)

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
                    audience = StaffAudience.fromRole(user.role),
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

/** Step-1 outcome: a pre-auth token (step 2 required) OR tokens directly (break-glass, OTP off). */
data class StaffLoginStep1Result(
    val otpRequired: Boolean,
    val preAuthToken: String? = null,
    val tokens: com.qleex.auth.dto.TokenResponseDto? = null,
    val mustChangePassword: Boolean? = null,
    /** Resolved step-2 method when [otpRequired]: `WEBAUTHN` or `EMAIL_OTP`. */
    val mfaMethod: String? = null,
    /** Set only on the break-glass (OTP-off) direct-token path — for the controller's risk evaluation. */
    val userId: UUID? = null,
)

/** Step-2 outcome: issued tokens + whether the staff member must change a temp password. */
data class StaffLoginVerifyResult(
    val tokens: com.qleex.auth.dto.TokenResponseDto,
    val mustChangePassword: Boolean,
    /** The authenticated staff user — for the controller's post-login risk evaluation (Phase 4a). */
    val userId: UUID,
)
