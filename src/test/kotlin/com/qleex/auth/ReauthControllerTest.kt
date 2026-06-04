package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Behavioural tests for [ReauthController]. The step-up endpoint is the
 * Stage-4 prerequisite that unblocks Stage-3 phone/email management flows.
 *
 * Coverage:
 *  - happy paths (PHONE + EMAIL channels)
 *  - missing identity for requested channel
 *  - wrong OTP → STEP_UP_FAILED audit + counter, BusinessRuleException
 *  - successful path emits STEP_UP_PASSED audit + counter and calls
 *    markStepUpPassed
 *  - no cross-channel side-effects (PHONE OTP attempt doesn't touch EMAIL
 *    identity's OTP rows)
 */
class ReauthControllerTest {

    private val reAuthService: ReAuthService = mock()
    private val otpCodeService: OtpCodeService = mock()
    private val identityRepo: UserAuthIdentityRepository = mock()
    private val staffMfaService: com.qleex.auth.mfa.StaffMfaService = mock()
    private val auditService: AuditService = mock()
    private lateinit var meterRegistry: SimpleMeterRegistry

    private lateinit var controller: ReauthController

    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val user = testUser(id = userId)

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        controller = ReauthController(reAuthService, otpCodeService, identityRepo, staffMfaService, auditService, meterRegistry)
    }

    private fun verifiedPhone(num: String) = UserAuthIdentity(
        user = user,
        provider = AuthProvider.PHONE,
        providerUserId = num,
        verified = true,
        accountContext = AccountContext.CLIENT,
    )

    private fun verifiedEmail(addr: String) = UserAuthIdentity(
        user = user,
        provider = AuthProvider.EMAIL,
        providerUserId = addr,
        verified = true,
        accountContext = AccountContext.CLIENT,
    )

    @Test
    fun `phone channel happy — verifies OTP and marks step-up passed`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(verifiedPhone("+79991234567")))
        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "123456")).thenReturn(true)
        whenever(reAuthService.markStepUpPassed(eq(userId), any())).thenReturn(com.qleex.auth.ReAuthService.MarkResult(issuedAt = Instant.parse("2026-05-25T12:00:00Z"), expiresAt = Instant.parse("2026-05-25T12:00:00Z").plus(java.time.Duration.ofMinutes(5))))

        val response = controller.reauth(user, ReauthRequestDto(otp = "123456", channel = ReauthChannel.PHONE))

        assertEquals(200, response.statusCode.value())
        assertNotNull(response.body!!.data!!.stepUpExpiresAt)
        verify(reAuthService).markStepUpPassed(eq(userId), any())
        assertEquals(
            1.0,
            meterRegistry.counter("auth.step_up.result", "result", "success", "channel", "PHONE").count(),
        )
    }

    @Test
    fun `email channel happy — verifies against email identity`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(verifiedEmail("user@example.com")))
        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "654321")).thenReturn(true)
        whenever(reAuthService.markStepUpPassed(eq(userId), any())).thenReturn(com.qleex.auth.ReAuthService.MarkResult(issuedAt = Instant.parse("2026-05-25T12:00:00Z"), expiresAt = Instant.parse("2026-05-25T12:00:00Z").plus(java.time.Duration.ofMinutes(5))))

        val response = controller.reauth(user, ReauthRequestDto(otp = "654321", channel = ReauthChannel.EMAIL))

        assertEquals(200, response.statusCode.value())
        verify(reAuthService).markStepUpPassed(eq(userId), any())
        // PHONE OTP NOT touched.
        verify(otpCodeService, never()).verify(any(), eq(OtpType.PHONE), any())
    }

    @Test
    fun `requested channel without verified identity — returns 400`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(emptyList())

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.reauth(user, ReauthRequestDto(otp = "123456", channel = ReauthChannel.PHONE))
        }
        assertEquals(ErrorCode.VALIDATION_ERROR, ex.errorCode)
        verify(otpCodeService, never()).verify(any(), any(), any())
        verify(reAuthService, never()).markStepUpPassed(any(), any())
    }

    @Test
    fun `wrong OTP — STEP_UP_FAILED audit + counter, OTP_MAX_ATTEMPTS error`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(verifiedPhone("+79991234567")))
        whenever(otpCodeService.verify("+79991234567", OtpType.PHONE, "000000")).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.reauth(user, ReauthRequestDto(otp = "000000", channel = ReauthChannel.PHONE))
        }
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
        verify(reAuthService, never()).markStepUpPassed(any(), any())

        val actionCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = actionCaptor.capture(),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        assertEquals("STEP_UP_FAILED", actionCaptor.firstValue)
        assertEquals(
            1.0,
            meterRegistry.counter("auth.step_up.result", "result", "failed", "channel", "PHONE").count(),
        )
    }

    @Test
    fun `OtpCodeService throws (expired) — handled as failed step-up, not 500`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(verifiedPhone("+79991234567")))
        whenever(otpCodeService.verify(any(), any(), any())).thenThrow(
            BusinessRuleException("expired", ErrorCode.OTP_EXPIRED),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.reauth(user, ReauthRequestDto(otp = "123456", channel = ReauthChannel.PHONE))
        }
        // runCatching swallows the throw → falls into the !verified branch →
        // surfaces as OTP_MAX_ATTEMPTS (matches the wire-shape FE expects).
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
    }

    @Test
    fun `STEP_UP_PASSED audit carries channel in metadata`() {
        whenever(identityRepo.findAllByUserId(userId)).thenReturn(listOf(verifiedEmail("user@example.com")))
        whenever(otpCodeService.verify("user@example.com", OtpType.EMAIL, "654321")).thenReturn(true)
        whenever(reAuthService.markStepUpPassed(eq(userId), any())).thenReturn(com.qleex.auth.ReAuthService.MarkResult(issuedAt = Instant.parse("2026-05-25T12:00:00Z"), expiresAt = Instant.parse("2026-05-25T12:00:00Z").plus(java.time.Duration.ofMinutes(5))))

        controller.reauth(user, ReauthRequestDto(otp = "654321", channel = ReauthChannel.EMAIL))

        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = eq("STEP_UP_PASSED"),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = metadataCaptor.capture(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        assertEquals("""{"channel":"EMAIL"}""", metadataCaptor.firstValue)
    }

    private val staffUser = testUser(id = userId, role = com.qleex.users.enums.Role.ADMIN)

    @Test
    fun `webauthn step-up happy — verifies passkey assertion and marks step-up passed`() {
        whenever(reAuthService.markStepUpPassed(eq(userId), any())).thenReturn(
            ReAuthService.MarkResult(
                issuedAt = Instant.parse("2026-06-04T10:00:00Z"),
                expiresAt = Instant.parse("2026-06-04T10:05:00Z"),
            ),
        )

        val response = controller.reauthWebauthnVerify(staffUser, ReauthWebauthnVerifyDto(assertion = "{}"))

        assertEquals(200, response.statusCode.value())
        verify(staffMfaService).finishAssertion(eq(userId), eq("{}"))
        verify(reAuthService).markStepUpPassed(eq(userId), any())
        assertEquals(
            1.0,
            meterRegistry.counter("auth.step_up.result", "result", "success", "channel", "WEBAUTHN").count(),
        )
    }

    @Test
    fun `webauthn step-up failure — bad assertion audits STEP_UP_FAILED and never marks passed`() {
        org.mockito.kotlin.doThrow(
            org.springframework.security.authentication.BadCredentialsException("nope"),
        ).whenever(staffMfaService).finishAssertion(eq(userId), any())

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.reauthWebauthnVerify(staffUser, ReauthWebauthnVerifyDto(assertion = "{}"))
        }

        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
        verify(reAuthService, never()).markStepUpPassed(any(), any())
        assertEquals(
            1.0,
            meterRegistry.counter("auth.step_up.result", "result", "failed", "channel", "WEBAUTHN").count(),
        )
    }

    @Test
    fun `webauthn step-up — non-staff caller is rejected before any credential lookup`() {
        // `user` is a CLIENT (testUser default) — passkeys are staff-only.
        assertThrows(BusinessRuleException::class.java) {
            controller.reauthWebauthnVerify(user, ReauthWebauthnVerifyDto(assertion = "{}"))
        }
        verify(staffMfaService, never()).finishAssertion(any(), any())
        verify(reAuthService, never()).markStepUpPassed(any(), any())
    }
}
