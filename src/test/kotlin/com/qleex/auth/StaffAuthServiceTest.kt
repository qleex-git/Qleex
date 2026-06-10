package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Optional

/**
 * Phase D follow-up — dedicated coverage for the C1.5 extraction.
 *
 * AuthServiceTest exercises the staff paths via the AuthService
 * delegate. These tests verify the same security-critical invariants
 * directly on StaffAuthService, independent of the delegate chain:
 *  - OTP consumption on the lockout path (so a leaked code can't be
 *    replayed once the lockout window expires).
 *  - Generic BadCredentialsException on every failure (enumeration
 *    resistance — no info-leak between "not found" / "blocked" / "bad
 *    password" / "wrong role").
 *  - Failed-attempt counter increments + locked-until set on threshold
 *    crossing — single account-locked email fired (not every attempt).
 *  - setStaffPassword rejects weak passwords from the dictionary.
 */
@ExtendWith(MockitoExtension::class)
class StaffAuthServiceTest {

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var refreshTokenRepository: com.qleex.users.repository.RefreshTokenRepository
    @Mock lateinit var otpCodeService: OtpCodeService
    @Mock lateinit var otpSendService: OtpSendService
    @Mock lateinit var passwordEncoder: PasswordEncoder
    @Mock lateinit var lifecycleEmailService: LifecycleEmailService
    @Mock lateinit var tokenIssuance: TokenIssuanceService
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var staffMfaService: com.qleex.auth.mfa.StaffMfaService
    @Mock lateinit var breachedPasswordChecker: com.qleex.auth.staff.BreachedPasswordChecker

    private lateinit var service: StaffAuthService
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var clock: Clock
    private val staffAuthProperties = StaffAuthProperties()
    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )

    @BeforeEach
    fun setUp() {
        clock = Clock.fixed(Instant.parse("2026-05-27T10:00:00Z"), ZoneId.of("UTC"))
        meterRegistry = SimpleMeterRegistry()
        service = StaffAuthService(
            userAuthIdentityRepository = userAuthIdentityRepository,
            userRepository = userRepository,
            refreshTokenRepository = refreshTokenRepository,
            otpCodeService = otpCodeService,
            otpSendService = otpSendService,
            staffOtpPendingTokenService = com.qleex.common.security.HmacTokenService(
                secret = "test-staff-preauth-secret",
                parser = com.qleex.auth.staff.StaffOtpPendingPayloadParser,
                clock = clock,
            ),
            passwordEncoder = passwordEncoder,
            staffAuthProperties = staffAuthProperties,
            appUrlProperties = appUrlProperties,
            lifecycleEmailService = lifecycleEmailService,
            tokenIssuance = tokenIssuance,
            auditService = auditService,
            objectMapper = ObjectMapper(),
            meterRegistry = meterRegistry,
            clock = clock,
            staffMfaService = staffMfaService,
            breachedPasswordChecker = breachedPasswordChecker,
        )
    }

    @Test
    fun `setStaffPassword — weak password from dictionary rejected`() {
        val staffId = java.util.UUID.randomUUID()
        val staff = testUser(role = com.qleex.users.enums.Role.ADMIN)
        whenever(userRepository.findById(staffId)).thenReturn(Optional.of(staff))

        // "password123!" is one of COMMON_WEAK_PASSWORDS — should reject as
        // BusinessRule (not BadCredentials — admin-callable surface, not login).
        assertThrows(BusinessRuleException::class.java) {
            service.setStaffPassword(staffId, "password123!")
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `setStaffPassword — non-staff target rejected`() {
        val clientId = java.util.UUID.randomUUID()
        val client = testUser(role = com.qleex.users.enums.Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(client))

        assertThrows(BusinessRuleException::class.java) {
            service.setStaffPassword(clientId, "ValidPass123!@")
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `setStaffPassword — valid password re-hashes and revokes all sessions`() {
        val staffId = java.util.UUID.randomUUID()
        val staff = testUser(role = com.qleex.users.enums.Role.ADMIN)
        whenever(userRepository.findById(staffId)).thenReturn(Optional.of(staff))
        whenever(passwordEncoder.encode(any())).thenReturn("new-hash")
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(emptyList())

        service.setStaffPassword(staffId, "NewValidPass1!")

        assertEquals("new-hash", staff.passwordHash)
        verify(userRepository).save(staff)
        // Admin-initiated reset is a compromise response — existing sessions MUST be killed.
        verify(refreshTokenRepository).deleteAllByUserId(staffId)
    }

    // ─── NEW chained login: staffLoginStep1 / staffLoginVerify ──────────────

    private fun staffWithEmail(
        role: com.qleex.users.enums.Role = com.qleex.users.enums.Role.ADMIN,
        verified: Boolean = true,
    ): Pair<com.qleex.users.entity.User, com.qleex.users.entity.UserAuthIdentity> {
        val user = testUser(role = role).apply { passwordHash = "encoded" }
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = user, provider = AuthProvider.EMAIL, providerUserId = "admin@example.com", verified = verified,
            id = java.util.UUID.randomUUID(),
        )
        return user to identity
    }

    @Test
    fun `staffLoginStep1 — happy path sends OTP and returns pre-auth token, no tokens leaked`() {
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)

        val result = service.staffLoginStep1("admin@example.com", "correct-password", "dev", StaffAudience.ADMIN)

        org.junit.jupiter.api.Assertions.assertTrue(result.otpRequired)
        org.junit.jupiter.api.Assertions.assertNotNull(result.preAuthToken)
        org.junit.jupiter.api.Assertions.assertNull(result.tokens)
        org.junit.jupiter.api.Assertions.assertNull(result.mustChangePassword) // never exposed in step 1
        verify(otpSendService).requestStaffEmailOtp(eq("admin@example.com"), eq(StaffAudience.ADMIN))
        verify(tokenIssuance, never()).generateTokens(any(), any(), any(), any(), any())
    }

    @Test
    fun `staffLoginStep1 — resets the failed-login counter on password success (no carry into step 2)`() {
        val (user, identity) = staffWithEmail()
        user.failedLoginAttempts = 4 // prior password failures must NOT bleed into the OTP step
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)

        service.staffLoginStep1("admin@example.com", "correct-password", "dev", StaffAudience.ADMIN)

        org.junit.jupiter.api.Assertions.assertEquals(0, user.failedLoginAttempts)
        org.junit.jupiter.api.Assertions.assertNull(user.lockedUntil)
    }

    @Test
    fun `staffLoginStep1 — unverified email rejected before OTP is sent`() {
        val (user, identity) = staffWithEmail(verified = false)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)

        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginStep1("admin@example.com", "correct-password", "dev", StaffAudience.ADMIN)
        }
        verify(otpSendService, never()).requestStaffEmailOtp(any(), any())
        verify(tokenIssuance, never()).generateTokens(any(), any(), any(), any(), any())
    }

    @Test
    fun `staffLoginStep1 — break-glass (otp disabled) mints tokens directly with mustChangePassword`() {
        val breakGlass = StaffAuthService(
            userAuthIdentityRepository, userRepository, refreshTokenRepository, otpCodeService, otpSendService,
            com.qleex.common.security.HmacTokenService("s", com.qleex.auth.staff.StaffOtpPendingPayloadParser, clock),
            passwordEncoder, StaffAuthProperties(otpRequired = false), appUrlProperties,
            lifecycleEmailService, tokenIssuance, auditService, ObjectMapper(), meterRegistry, clock, staffMfaService,
            breachedPasswordChecker,
        )
        val (user, identity) = staffWithEmail()
        user.mustChangePassword = true
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")
        whenever(tokenIssuance.generateTokens(eq(user), eq("dev"), eq(AuthProvider.EMAIL), any(), any())).thenReturn(tokens)

        val result = breakGlass.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        org.junit.jupiter.api.Assertions.assertFalse(result.otpRequired)
        assertEquals(tokens, result.tokens)
        assertEquals(true, result.mustChangePassword)
        verify(otpSendService, never()).requestStaffEmailOtp(any(), any())
    }

    @Test
    fun `staffLoginVerify — valid pre-auth token + OTP mints tokens and surfaces mustChangePassword`() {
        val (user, identity) = staffWithEmail()
        user.mustChangePassword = true
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val step1 = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        whenever(userAuthIdentityRepository.findById(identity.id!!)).thenReturn(Optional.of(identity))
        whenever(otpCodeService.verify(eq("admin@example.com"), eq(OtpType.EMAIL_STAFF), eq("123456"))).thenReturn(true)
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")
        whenever(tokenIssuance.generateTokens(eq(user), eq("dev"), eq(AuthProvider.EMAIL), any(), any())).thenReturn(tokens)

        val result = service.staffLoginVerify(step1.preAuthToken!!, "123456", "dev")

        assertEquals(tokens, result.tokens)
        assertEquals(true, result.mustChangePassword)
    }

    @Test
    fun `staffLoginVerify — multi-email account verifies against the address the OTP was sent to`() {
        // Regression for the admin/support "код неверный": an account with >1 verified EMAIL
        // identity must verify the OTP against the address step 1 matched + mailed (carried in the
        // pre-auth token as emailIdentityId), NOT an arbitrary verified email. The old emailFor()
        // path used firstOrNull (no ordering) and could pick the wrong address → false rejection.
        val (user, loginIdentity) = staffWithEmail() // providerUserId = admin@example.com
        // A second, also-verified email on the same account — the trap the old code could fall into.
        com.qleex.users.entity.UserAuthIdentity(
            user = user, provider = AuthProvider.EMAIL, providerUserId = "personal@gmail.com", verified = true,
            id = java.util.UUID.randomUUID(),
        )
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(loginIdentity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val step1 = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        whenever(userAuthIdentityRepository.findById(loginIdentity.id!!)).thenReturn(Optional.of(loginIdentity))
        // Code is valid ONLY for the login address; the other email would (correctly) miss.
        whenever(otpCodeService.verify(eq("admin@example.com"), eq(OtpType.EMAIL_STAFF), eq("123456"))).thenReturn(true)
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")
        whenever(tokenIssuance.generateTokens(eq(user), eq("dev"), eq(AuthProvider.EMAIL), any(), any())).thenReturn(tokens)

        val result = service.staffLoginVerify(step1.preAuthToken!!, "123456", "dev")

        assertEquals(tokens, result.tokens)
        // Pin it: the OTP was verified against the matched login address, not the other email.
        verify(otpCodeService).verify(eq("admin@example.com"), eq(OtpType.EMAIL_STAFF), eq("123456"))
        verify(otpCodeService, never()).verify(eq("personal@gmail.com"), any(), any())
    }

    @Test
    fun `staffLoginVerify — pre-auth email identity revoked between steps is rejected`() {
        // Fail-closed: if the matched EMAIL identity disappears (or is unverified/reassigned)
        // before step 2, resolveOtpEmail must reject rather than fall back to another address.
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val step1 = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        whenever(userAuthIdentityRepository.findById(identity.id!!)).thenReturn(Optional.empty())

        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginVerify(step1.preAuthToken!!, "123456", "dev")
        }
        verify(otpCodeService, never()).verify(any(), any(), any())
    }

    @Test
    fun `staffLoginVerify — garbage pre-auth token rejected without user lookup`() {
        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginVerify("not-a-valid-token", "123456", "dev")
        }
        verify(userRepository, never()).findByIdForUpdate(any())
    }

    @Test
    fun `staffLoginVerify — failed OTP increments lockout counter and rejects`() {
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val step1 = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)
        whenever(userAuthIdentityRepository.findById(identity.id!!)).thenReturn(Optional.of(identity))
        whenever(otpCodeService.verify(any(), any(), any())).thenReturn(false)

        val before = user.failedLoginAttempts
        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginVerify(step1.preAuthToken!!, "000000", "dev")
        }
        org.junit.jupiter.api.Assertions.assertEquals(before + 1, user.failedLoginAttempts)
        verify(tokenIssuance, never()).generateTokens(any(), any(), any(), any(), any())
    }

    @Test
    fun `staffLoginVerify — password changed between steps invalidates the pre-auth token`() {
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        val step1 = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        // Simulate a password change after step 1: passwordChangedAt now differs from the
        // value snapshotted into the pre-auth token.
        user.passwordChangedAt = Instant.now(clock).plusSeconds(1)

        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginVerify(step1.preAuthToken!!, "123456", "dev")
        }
        verify(otpCodeService, never()).verify(any(), any(), any())
    }

    // ─── WebAuthn / recovery (sticky method policy) ─────────────────────────

    /** Drive an enrolled-staff step 1 → returns (user, identity, preAuthToken). */
    private fun enrolledStep1(): Triple<com.qleex.users.entity.User, com.qleex.users.entity.UserAuthIdentity, String> {
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        whenever(staffMfaService.isEnrolled(any())).thenReturn(true)
        val r = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)
        return Triple(user, identity, r.preAuthToken!!)
    }

    @Test
    fun `staffLoginStep1 — enrolled staff get WEBAUTHN method and NO OTP email`() {
        val (user, identity) = staffWithEmail()
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserId(any(), any())).thenReturn(identity)
        whenever(userRepository.findByIdForUpdate(any())).thenReturn(user)
        whenever(passwordEncoder.matches(any(), any())).thenReturn(true)
        whenever(staffMfaService.isEnrolled(any())).thenReturn(true)

        val r = service.staffLoginStep1("admin@example.com", "pw", "dev", StaffAudience.ADMIN)

        assertEquals("WEBAUTHN", r.mfaMethod)
        org.junit.jupiter.api.Assertions.assertNotNull(r.preAuthToken)
        verify(otpSendService, never()).requestStaffEmailOtp(any(), any()) // no live OTP in a mailbox
    }

    @Test
    fun `staffLoginVerify — enrolled staff cannot use email-OTP (downgrade blocked)`() {
        val (_, _, token) = enrolledStep1()
        // allowOtpFallback defaults false → OTP rejected for an enrolled user.
        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginVerify(token, "123456", "dev")
        }
        verify(otpCodeService, never()).verify(any(), any(), any())
    }

    @Test
    fun `staffLoginWebauthnVerify — valid assertion mints tokens`() {
        val (user, _, token) = enrolledStep1()
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")
        whenever(tokenIssuance.generateTokens(eq(user), eq("dev"), eq(AuthProvider.EMAIL), any(), any())).thenReturn(tokens)

        val res = service.staffLoginWebauthnVerify(token, "{assertion}", "dev")

        assertEquals(tokens, res.tokens)
        verify(staffMfaService).finishAssertion(any(), eq("{assertion}"))
    }

    @Test
    fun `staffLoginWebauthnVerify — failed assertion accrues lockout and rejects`() {
        val (user, _, token) = enrolledStep1()
        org.mockito.kotlin.doThrow(BadCredentialsException("bad"))
            .whenever(staffMfaService).finishAssertion(any(), any())

        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginWebauthnVerify(token, "{bad}", "dev")
        }
        org.junit.jupiter.api.Assertions.assertEquals(1, user.failedLoginAttempts)
        verify(tokenIssuance, never()).generateTokens(any(), any(), any(), any(), any())
    }

    @Test
    fun `staffLoginRecovery — valid code mints tokens and forces re-enrollment`() {
        val (user, identity, token) = enrolledStep1()
        whenever(staffMfaService.consumeRecoveryCode(any(), eq("aaaa-bbbb-cccc"))).thenReturn(true)
        whenever(userAuthIdentityRepository.findAllByUserId(any())).thenReturn(listOf(identity))
        val tokens = TokenResponseDto(accessToken = "at", refreshToken = "rt")
        whenever(tokenIssuance.generateTokens(eq(user), eq("dev"), eq(AuthProvider.EMAIL), any(), any())).thenReturn(tokens)

        val res = service.staffLoginRecovery(token, "aaaa-bbbb-cccc", "dev")

        assertEquals(tokens, res.tokens)
        org.junit.jupiter.api.Assertions.assertTrue(user.mustReenrollMfa)
    }

    @Test
    fun `staffLoginRecovery — invalid code rejected, no tokens`() {
        val (_, _, token) = enrolledStep1()
        whenever(staffMfaService.consumeRecoveryCode(any(), any())).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            service.staffLoginRecovery(token, "wrong", "dev")
        }
        verify(tokenIssuance, never()).generateTokens(any(), any(), any(), any(), any())
    }
}
