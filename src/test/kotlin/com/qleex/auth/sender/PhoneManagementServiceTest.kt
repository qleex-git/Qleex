package com.qleex.auth.sender

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpIssue
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Behavioural tests for [PhoneManagementService]. Same coverage shape as
 * EmailManagementServiceTest — failure modes that matter for security:
 *  - already-attached phone (no second add)
 *  - phone taken by another user (race + pre-check)
 *  - active pending change (refuse second concurrent)
 *  - revert single-use (consume returns 0 → expired)
 *  - staff rejected on all four ops
 *
 * Plus happy paths for add/verify-add/request-change/confirm-change/revert
 * to lock the behavioural contract before frontend wiring.
 */
class PhoneManagementServiceTest {

    private val now: Instant = Instant.parse("2026-05-25T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val identityRepo: UserAuthIdentityRepository = mock()
    private val pendingRepo: PendingPhoneChangeRepository = mock()
    private val otpService: OtpCodeService = mock()
    private val smsSender: SmsSender = mock()
    private val auditService: AuditService = mock()
    private val suspiciousActivitySignals: SuspiciousActivitySignals = mock()
    private lateinit var meterRegistry: io.micrometer.core.instrument.simple.SimpleMeterRegistry
    private val managementProps = PhoneManagementProperties(
        enabled = true,
        changeCooldownHours = 48,
        revertWindowHours = 24,
        otpTtlSeconds = 300,
    )
    private val unsubscribeProps = UnsubscribeProperties(
        secret = "test-secret-min-32-bytes-base64-pad",
        tokenTtlDays = 30,
    )

    private lateinit var service: PhoneManagementService
    private val userId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val user = testUser(id = userId)

    @BeforeEach
    fun setUp() {
        meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()
        service = PhoneManagementService(
            identityRepo, pendingRepo, otpService, smsSender, auditService,
            managementProps, unsubscribeProps, clock,
            meterRegistry = meterRegistry,
            suspiciousActivitySignals = suspiciousActivitySignals,
        )
    }

    private fun verifiedPhone(num: String): UserAuthIdentity = UserAuthIdentity(
        user = user,
        provider = AuthProvider.PHONE,
        providerUserId = num,
        verified = true,
        accountContext = AccountContext.CLIENT,
    )

    // ── add ──────────────────────────────────────────────────────────────────

    @Test
    fun `requestAdd happy — generates OTP and sends SMS`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(otpService.generate("+79991234567", OtpType.PHONE_ADD))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestAdd(user, "+79991234567")

        verify(smsSender).sendSms(eq("+79991234567"), eq("Qleex: код 123456"))
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "add_request", "result", "success").count(),
        )
    }

    @Test
    fun `requestAdd normalizes RU 8-prefix → +7 before OTP issuance`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(otpService.generate("+79991234567", OtpType.PHONE_ADD))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "654321", expiresAt = now.plusSeconds(300)))

        // User types `8 (999) 123-45-67` with formatting noise — PhoneNormalizer
        // strips, maps 8→+7, validates length. OTP is issued against the
        // canonical E.164 form (matches DB CHECK + uniqueness index).
        service.requestAdd(user, "8 (999) 123-45-67")

        verify(otpService).generate("+79991234567", OtpType.PHONE_ADD)
        verify(smsSender).sendSms(eq("+79991234567"), any())
    }

    @Test
    fun `requestAdd rejected path increments result=rejected counter`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))

        assertThrows(BusinessRuleException::class.java) { service.requestAdd(user, "+79991234567") }

        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "add_request", "result", "rejected").count(),
        )
    }

    @Test
    fun `requestAdd refuses when user already has verified phone — must use change flow`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(user, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_ALREADY_VERIFIED, ex.errorCode)
        verify(otpService, never()).generate(any(), any())
    }

    @Test
    fun `requestAdd refuses when phone already taken by another verified user`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        val otherIdentity = UserAuthIdentity(
            user = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000bb")),
            provider = AuthProvider.PHONE,
            providerUserId = "+79997654321",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79997654321")).thenReturn(otherIdentity)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(user, "+79997654321")
        }
        assertEquals(ErrorCode.PHONE_ALREADY_TAKEN, ex.errorCode)
    }

    @Test
    fun `verifyAdd happy — saves new PHONE identity`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_ADD, "123456")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)

        service.verifyAdd(user, "+79991234567", "123456")

        val captured = argumentCaptor<UserAuthIdentity>()
        verify(identityRepo).save(captured.capture())
        assertEquals("+79991234567", captured.firstValue.providerUserId)
        assertTrue(captured.firstValue.verified)
        assertEquals(AuthProvider.PHONE, captured.firstValue.provider)
    }

    @Test
    fun `verifyAdd refuses when OTP wrong`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        whenever(otpService.verify(any(), any(), any())).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.verifyAdd(user, "+79991234567", "wrong0")
        }
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
        verify(identityRepo, never()).save(any())
    }

    @Test
    fun `verifyAdd handles parallel-save race via DataIntegrityViolation → PHONE_ALREADY_TAKEN`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)
        whenever(otpService.verify(any(), any(), any())).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(any(), any())).thenReturn(null)
        whenever(identityRepo.save(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("uq_identity violation"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.verifyAdd(user, "+79991234567", "123456")
        }
        assertEquals(ErrorCode.PHONE_ALREADY_TAKEN, ex.errorCode)
    }

    // ── change ───────────────────────────────────────────────────────────────

    @Test
    fun `requestChange refuses without current phone`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_NO_VERIFIED_IDENTITY, ex.errorCode)
    }

    @Test
    fun `requestChange refuses when new equals current`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234567"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "+79991234567")
        }
        assertEquals(ErrorCode.VALIDATION_ERROR, ex.errorCode)
    }

    @Test
    fun `requestChange refuses inside 48h cooldown`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        val recentChange = PendingPhoneChange(
            user = user,
            oldPhone = "+79991234400",
            newPhone = "+79991234500",
            revertTokenHash = "irrelevant",
            oldPhoneAlertSentAt = now.minusSeconds(24 * 3600),
            revertExpiresAt = now,
            createdAt = now.minusSeconds(24 * 3600),
            finalizedAt = now,
        )
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(listOf(recentChange))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_CHANGE_COOLDOWN, ex.errorCode)
    }

    @Test
    fun `requestChange refuses when active pending change exists`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(
            PendingPhoneChange(
                user = user,
                oldPhone = "+79991234500",
                newPhone = "+79991234600",
                revertTokenHash = "h",
                oldPhoneAlertSentAt = now.minusSeconds(60),
                revertExpiresAt = now.plusSeconds(86_400),
            ),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_CHANGE_PENDING, ex.errorCode)
    }

    @Test
    fun `requestChange happy — generates OTP to NEW phone + audits`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        whenever(otpService.generate("+79991234567", OtpType.PHONE_CHANGE))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "654321", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "+79991234567")

        verify(otpService).generate("+79991234567", OtpType.PHONE_CHANGE)
        verify(smsSender).sendSms(eq("+79991234567"), eq("Qleex: код 654321"))
        // Audit row carries OLD → NEW masked transition.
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
        assertEquals("PHONE_CHANGE_REQUESTED", actionCaptor.firstValue)
    }

    // ── suspicious-pattern detectors (L1) ───────────────────────────────────

    @Test
    fun `requestChange audits SUSPICIOUS_PHONE_CHANGE_AFTER_PASSWORD when password changed inside the 5-min window (L1)`() {
        // Attacker hijacks a session, sets a new password, then changes the
        // phone identity to lock the victim out of recovery. Detector emits
        // but DOES NOT block — the change request still proceeds.
        user.passwordChangedAt = now.minusSeconds(3 * 60)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(otpService.generate("+79991234567", OtpType.PHONE_CHANGE))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "+79991234567")

        // Two audit rows fire — SUSPICIOUS first (before OTP issue), then
        // the regular PHONE_CHANGE_REQUESTED. Order is LOAD-BEARING: the
        // detector MUST run before `otpCodeService.generate` so the alert
        // reaches ops before the OTP lands in the attacker-controlled SIM.
        val actionCaptor = argumentCaptor<String>()
        org.mockito.kotlin.verify(auditService, org.mockito.kotlin.times(2)).log(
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
        assertEquals(
            listOf("SUSPICIOUS_PHONE_CHANGE_AFTER_PASSWORD", "PHONE_CHANGE_REQUESTED"),
            actionCaptor.allValues,
        )
        assertEquals(
            1.0,
            meterRegistry.counter("phone.suspicious_pattern", "pattern", "phone_change_after_password").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit suspicious-pattern when password change was 10 min ago`() {
        user.passwordChangedAt = now.minusSeconds(10 * 60)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(otpService.generate("+79991234567", OtpType.PHONE_CHANGE))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "+79991234567")

        val actionCaptor = argumentCaptor<String>()
        org.mockito.kotlin.verify(auditService).log(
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
        assertEquals("PHONE_CHANGE_REQUESTED", actionCaptor.firstValue)
        assertEquals(
            0.0,
            meterRegistry.counter("phone.suspicious_pattern", "pattern", "phone_change_after_password").count(),
        )
    }

    @Test
    fun `requestChange audits SUSPICIOUS_PHONE_CHANGE_AFTER_DEVICE_CHANGE when new-device marker is fresh (L1)`() {
        // Device-takeover → phone-takeover pivot. Wider 10-min window than
        // password (legitimate device-setup users may update contact info
        // shortly after).
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(userId))
            .thenReturn(now.minusSeconds(5 * 60))
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(otpService.generate("+79991234567", OtpType.PHONE_CHANGE))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "+79991234567")

        val actionCaptor = argumentCaptor<String>()
        org.mockito.kotlin.verify(auditService, org.mockito.kotlin.times(2)).log(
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
        assertEquals(
            listOf("SUSPICIOUS_PHONE_CHANGE_AFTER_DEVICE_CHANGE", "PHONE_CHANGE_REQUESTED"),
            actionCaptor.allValues,
        )
        assertEquals(
            1.0,
            meterRegistry.counter("phone.suspicious_pattern", "pattern", "phone_change_after_device_change").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit device-change pattern when marker is absent (signals service down or no recent device)`() {
        // Fail-open posture: empty marker means no detector signal — the
        // calling flow proceeds without an audit row.
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(userId)).thenReturn(null)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(userId), any<PageRequest>())).thenReturn(emptyList())
        whenever(otpService.generate("+79991234567", OtpType.PHONE_CHANGE))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "+79991234567")

        assertEquals(
            0.0,
            meterRegistry.counter("phone.suspicious_pattern", "pattern", "phone_change_after_device_change").count(),
        )
    }

    // ── confirm ─────────────────────────────────────────────────────────────

    @Test
    fun `confirmChange happy — swaps identity + persists pending + returns ChangeOutcome`() {
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)

        val outcome = service.confirmChange(user, "+79991234567", "654321")

        assertEquals("+79991234500", outcome.oldPhone)
        assertEquals("+79991234567", outcome.newPhone)
        assertNotNull(outcome.revertToken)
        assertTrue(outcome.revertToken.isNotBlank())
        // Identity row mutated in-place to new number.
        assertEquals("+79991234567", identity.providerUserId)
        // Pending row saved with anchor at clock-now + window matches props.
        val pendingCaptor = argumentCaptor<PendingPhoneChange>()
        verify(pendingRepo).save(pendingCaptor.capture())
        assertEquals("+79991234500", pendingCaptor.firstValue.oldPhone)
        assertEquals("+79991234567", pendingCaptor.firstValue.newPhone)
        assertEquals(now, pendingCaptor.firstValue.oldPhoneAlertSentAt)
        assertEquals(now.plusSeconds(24 * 3600), pendingCaptor.firstValue.revertExpiresAt)
        // Review M5 — pin the success counter at the proxy boundary. A regression
        // that moves recordAction("success") out of the instrument wrapper would
        // silently stop emitting the counter that change-rate dashboards
        // depend on.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "change_confirm", "result", "success").count(),
        )
    }

    @Test
    fun `confirmChange handles parallel-save DataIntegrityViolation → PHONE_ALREADY_TAKEN`() {
        // Review M6 — covers the race where another user claims the new number
        // between our pre-OTP isPhoneTakenByAnotherUser check and the save.
        // The DB unique index (uq_identity_provider_userid_context OR
        // uq_pending_phone_changes_new_phone_active) fires; we translate to
        // BusinessRuleException for the correct 409 envelope.
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        whenever(identityRepo.save(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("uq_identity violation"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.confirmChange(user, "+79991234567", "654321")
        }
        assertEquals(ErrorCode.PHONE_ALREADY_TAKEN, ex.errorCode)
        // Pending row must NOT be saved when the identity-swap failed.
        verify(pendingRepo, never()).save(any<PendingPhoneChange>())
    }

    @Test
    fun `confirmChange refuses wrong OTP`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(verifiedPhone("+79991234500"))
        whenever(otpService.verify(any(), any(), any())).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.confirmChange(user, "+79991234567", "wrong0")
        }
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
        verify(identityRepo, never()).save(any<UserAuthIdentity>())
        verify(pendingRepo, never()).save(any<PendingPhoneChange>())
    }

    @Test
    fun `confirmChange refuses if no current phone`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE)).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.confirmChange(user, "+79991234567", "654321")
        }
        assertEquals(ErrorCode.PHONE_NO_VERIFIED_IDENTITY, ex.errorCode)
    }

    // ── revert ──────────────────────────────────────────────────────────────

    @Test
    fun `executeRevert happy — consumes token + rolls back identity`() {
        // Issue a real change first to obtain a valid token.
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        val outcome = service.confirmChange(user, "+79991234567", "654321")
        val token = outcome.revertToken

        // Now wire the revert path: the pending row exists, atomic consume succeeds.
        val pendingId = (org.mockito.Mockito.mockingDetails(pendingRepo).invocations
            .first { it.method.name == "save" }
            .arguments[0] as PendingPhoneChange).id
        val pending = PendingPhoneChange(
            user = user,
            oldPhone = "+79991234500",
            newPhone = "+79991234567",
            revertTokenHash = "irrelevant-the-lookup-uses-the-hash",
            oldPhoneAlertSentAt = now,
            revertExpiresAt = now.plusSeconds(24 * 3600),
            createdAt = now,
            id = pendingId,
        )
        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(pending)
        whenever(pendingRepo.consumeRevertAtomic(any(), any())).thenReturn(1)

        val result = service.executeRevert(token)

        assertTrue(result is PhoneManagementService.RevertOutcome.Reverted)
        val reverted = result as PhoneManagementService.RevertOutcome.Reverted
        assertEquals("+79991234500", reverted.oldPhone)
        assertEquals("+79991234567", reverted.newPhone)
        // Identity rolled back in-place to old number.
        assertEquals("+79991234500", identity.providerUserId)
    }

    @Test
    fun `executeRevert returns Expired when atomic consume returns 0 (race)`() {
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        val outcome = service.confirmChange(user, "+79991234567", "654321")

        val pendingId = (org.mockito.Mockito.mockingDetails(pendingRepo).invocations
            .first { it.method.name == "save" }
            .arguments[0] as PendingPhoneChange).id
        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(
            PendingPhoneChange(
                user = user, oldPhone = "+79991234500", newPhone = "+79991234567",
                revertTokenHash = "h", oldPhoneAlertSentAt = now,
                revertExpiresAt = now.plusSeconds(24 * 3600), createdAt = now, id = pendingId,
            ),
        )
        // Race: another request just consumed first.
        whenever(pendingRepo.consumeRevertAtomic(any(), any())).thenReturn(0)

        val result = service.executeRevert(outcome.revertToken)
        assertEquals(PhoneManagementService.RevertOutcome.Expired, result)
    }

    @Test
    fun `executeRevert returns Invalid on tampered token`() {
        val result = service.executeRevert("clearly-not-a-real-token")
        assertEquals(PhoneManagementService.RevertOutcome.Invalid, result)
        // Tampered tag distinguishes from Expired (legitimate stale-link click).
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "revert_execute", "result", "tampered").count(),
        )
    }

    @Test
    fun `lookupRevert renders mask of new phone when token + row valid`() {
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        val outcome = service.confirmChange(user, "+79991234567", "654321")
        val pendingId = (org.mockito.Mockito.mockingDetails(pendingRepo).invocations
            .first { it.method.name == "save" }
            .arguments[0] as PendingPhoneChange).id

        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(
            PendingPhoneChange(
                user = user, oldPhone = "+79991234500", newPhone = "+79991234567",
                revertTokenHash = "h", oldPhoneAlertSentAt = now,
                revertExpiresAt = now.plusSeconds(24 * 3600), createdAt = now, id = pendingId,
            ),
        )

        val result = service.lookupRevert(outcome.revertToken)
        assertTrue(result is PhoneManagementService.RevertLookup.Renderable)
        val renderable = result as PhoneManagementService.RevertLookup.Renderable
        // Mask format: reveal-last-2, country prefix + asterisk bullets.
        assertEquals("+7 *** *** ** 67", renderable.maskedNewPhone)
    }

    // ── staff rejection ─────────────────────────────────────────────────────

    @Test
    fun `requestAdd rejects staff role with PHONE_MANAGEMENT_DISABLED`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.SUPPORT)
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(staffUser, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_MANAGEMENT_DISABLED, ex.errorCode)
        // Staff guard fires BEFORE any repo lookup or OTP issuance.
        verify(identityRepo, never()).findFirstByUserIdAndProviderAndVerifiedTrue(any(), any())
        verify(otpService, never()).generate(any(), any())
        verify(smsSender, never()).sendSms(any(), any())
    }

    @Test
    fun `verifyAdd rejects staff role with PHONE_MANAGEMENT_DISABLED`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.ADMIN)
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.verifyAdd(staffUser, "+79991234567", "123456")
        }
        assertEquals(ErrorCode.PHONE_MANAGEMENT_DISABLED, ex.errorCode)
        verify(otpService, never()).verify(any(), any(), any())
    }

    @Test
    fun `requestChange rejects staff role with PHONE_MANAGEMENT_DISABLED`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.SUPPORT)
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(staffUser, "+79991234567")
        }
        assertEquals(ErrorCode.PHONE_MANAGEMENT_DISABLED, ex.errorCode)
    }

    @Test
    fun `confirmChange rejects staff role with PHONE_MANAGEMENT_DISABLED`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.ADMIN)
        val ex = assertThrows(BusinessRuleException::class.java) {
            service.confirmChange(staffUser, "+79991234567", "654321")
        }
        assertEquals(ErrorCode.PHONE_MANAGEMENT_DISABLED, ex.errorCode)
        verify(identityRepo, never()).save(any<UserAuthIdentity>())
    }

    @Test
    fun `staff rejection does NOT bump per-action result=rejected counter (M4 de-dup)`() {
        // Review M4: staff_blocked is the authoritative signal for staff probes.
        // The per-action result=rejected counter is reserved for user-input
        // rejections (already-attached, taken, cooldown). Mixing the two would
        // pollute dashboards that alert on add_request/rejected spikes.
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.SUPPORT)
        assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(staffUser, "+79991234567")
        }
        assertEquals(
            0.0,
            meterRegistry.counter("phone.management.action", "action", "add_request", "result", "rejected").count(),
        )
        // staff_blocked counter DOES fire — the authoritative signal.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.staff_blocked", "role", "SUPPORT").count(),
        )
    }

    @Test
    fun `lookupRevert returns Invalid on tampered token + bumps tampered counter`() {
        val result = service.lookupRevert("clearly-not-a-real-token")
        assertEquals(PhoneManagementService.RevertLookup.Invalid, result)
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "revert_lookup", "result", "tampered").count(),
        )
    }

    @Test
    fun `executeRevert identity-drift guard (H1) — surfaces Expired without rollback when current phone diverged`() {
        // Review H1: cooldown (48h) > revert window (24h) makes A→B→C impossible
        // in practice, but defence-in-depth — if it ever happens (admin tool,
        // clock skew, config drift), we MUST NOT overwrite C with A.
        val identity = verifiedPhone("+79991234500")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)
        whenever(otpService.verify("+79991234567", OtpType.PHONE_CHANGE, "654321")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.PHONE, "+79991234567")).thenReturn(null)
        val outcome = service.confirmChange(user, "+79991234567", "654321")

        // Now simulate "user did a SECOND change to a third number" — the
        // identity has drifted from pending.newPhone (which our revert token
        // references) to a different value.
        identity.providerUserId = "+79997777777" // imagined C
        val pendingId = (org.mockito.Mockito.mockingDetails(pendingRepo).invocations
            .first { it.method.name == "save" }
            .arguments[0] as PendingPhoneChange).id
        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(
            PendingPhoneChange(
                user = user, oldPhone = "+79991234500", newPhone = "+79991234567",
                revertTokenHash = "h", oldPhoneAlertSentAt = now,
                revertExpiresAt = now.plusSeconds(24 * 3600), createdAt = now, id = pendingId,
            ),
        )
        whenever(pendingRepo.consumeRevertAtomic(any(), any())).thenReturn(1)

        val result = service.executeRevert(outcome.revertToken)
        assertEquals(PhoneManagementService.RevertOutcome.Expired, result)
        // Critical: identity was NOT mutated to pending.oldPhone — it stays at C.
        assertEquals("+79997777777", identity.providerUserId)
        // Counter fires for ops visibility.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.revert.identity_drift").count(),
        )
    }

    @Test
    fun `staff rejection audits + bumps counter`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.FINANCE)
        assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(staffUser, "+79991234567")
        }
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
        assertEquals("STAFF_PHONE_MANAGEMENT_BLOCKED", actionCaptor.firstValue)
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.staff_blocked", "role", "FINANCE").count(),
        )
    }

    // ── cancelActiveChange — Stage-3 tail (authenticated UI cancel) ──────────

    private fun activePending(
        oldPhone: String,
        newPhone: String,
        revokedAt: Instant? = null,
    ): PendingPhoneChange = PendingPhoneChange(
        user = user,
        oldPhone = oldPhone,
        newPhone = newPhone,
        revertTokenHash = "hash",
        oldPhoneAlertSentAt = now,
        revertExpiresAt = now.plusSeconds(86400),
        createdAt = now,
        revokedAt = revokedAt,
    )

    @Test
    fun `cancelActiveChange returns NoActive when no pending row exists`() {
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)

        val result = service.cancelActiveChange(user)

        assertEquals(PhoneManagementService.CancelOutcome.NoActive, result)
        verify(pendingRepo, never()).cancelActiveByUserId(any(), any())
        verify(auditService, never()).log(
            action = eq("PHONE_CHANGE_REVOKED_BY_USER"),
            actorId = org.mockito.kotlin.anyOrNull(),
            entityType = org.mockito.kotlin.anyOrNull(),
            entityId = org.mockito.kotlin.anyOrNull(),
            metadata = org.mockito.kotlin.anyOrNull(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `cancelActiveChange happy path - swaps identity back, audits, marks revoked`() {
        val pending = activePending(oldPhone = "+79991111111", newPhone = "+79992222222")
        val identity = verifiedPhone("+79992222222") // currently the NEW number (post-confirm)
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(pending)
        whenever(pendingRepo.cancelActiveByUserId(eq(userId), any())).thenReturn(1)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)

        val result = service.cancelActiveChange(user)

        assertTrue(result is PhoneManagementService.CancelOutcome.Cancelled)
        val cancelled = result as PhoneManagementService.CancelOutcome.Cancelled
        assertEquals("+79991111111", cancelled.oldPhone)
        assertEquals("+79992222222", cancelled.newPhone)
        // Identity flipped back to the old number.
        assertEquals("+79991111111", identity.providerUserId)
        verify(identityRepo).save(identity)
        // Audit fires with the right action.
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
        assertEquals("PHONE_CHANGE_REVOKED_BY_USER", actionCaptor.firstValue)
        // Counter recorded the success.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "change_cancel", "result", "success").count(),
        )
    }

    @Test
    fun `cancelActiveChange lost-race (cancelActiveByUserId returns 0) returns NoActive`() {
        // Could happen if SMS-link revert just consumed the row, or if the
        // cleanup scheduler finalized it after expiry — both terminal.
        val pending = activePending(oldPhone = "+79991111111", newPhone = "+79992222222")
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(pending)
        whenever(pendingRepo.cancelActiveByUserId(eq(userId), any())).thenReturn(0)

        val result = service.cancelActiveChange(user)

        assertEquals(PhoneManagementService.CancelOutcome.NoActive, result)
        verify(identityRepo, never()).save(any())
    }

    @Test
    fun `cancelActiveChange with identity drift - row revoked but identity NOT mutated`() {
        // Scenario: row.newPhone is +79992222222 (the change the user is
        // cancelling) but identity.providerUserId is +79993333333 (a third
        // value, e.g. set by an admin tool). Cancelling must NOT overwrite
        // the third value with the old one — surface as drift.
        val pending = activePending(oldPhone = "+79991111111", newPhone = "+79992222222")
        val identity = verifiedPhone("+79993333333")
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(pending)
        whenever(pendingRepo.cancelActiveByUserId(eq(userId), any())).thenReturn(1)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.PHONE))
            .thenReturn(identity)

        val result = service.cancelActiveChange(user)

        assertTrue(result is PhoneManagementService.CancelOutcome.CancelledWithIdentityDrift)
        // Identity NOT mutated.
        assertEquals("+79993333333", identity.providerUserId)
        verify(identityRepo, never()).save(any())
        // Drift counter incremented.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.cancel.identity_drift").count(),
        )
    }

    @Test
    fun `cancelActiveChange rejects staff before mutation`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.FINANCE)
        assertThrows(BusinessRuleException::class.java) {
            service.cancelActiveChange(staffUser)
        }
        verify(pendingRepo, never()).cancelActiveByUserId(any(), any())
    }

    @Test
    fun `getActiveChange returns null when no pending row`() {
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)
        assertEquals(null, service.getActiveChange(user))
    }

    @Test
    fun `getActiveChange returns the active row when one exists`() {
        val pending = activePending("+79991111111", "+79992222222")
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(pending)
        assertEquals(pending, service.getActiveChange(user))
    }

    @Test
    fun `getActiveChange rejects staff (review LOW — class-level invariant)`() {
        val staffUser = testUser(id = UUID.randomUUID(), role = Role.FINANCE)
        assertThrows(BusinessRuleException::class.java) {
            service.getActiveChange(staffUser)
        }
        verify(pendingRepo, never()).findActiveByUserId(any(), any())
    }

    @Test
    fun `cancelActiveChange respects revertExpiresAt - expired rows return NoActive (review HIGH)`() {
        // Reviewer HIGH-1 closure: a row whose revert_expires_at has passed
        // but which the cleanup scheduler (daily at 04:45) hasn't yet
        // finalized would, prior to this fix, still be cancellable for
        // ~0-28 hours. The repository filter `AND p.revertExpiresAt > :now`
        // now matches consumeRevertAtomic; the service test pin asserts the
        // expired-row path via the repo returning null (the SQL filter
        // does the actual exclusion at the DB layer — Mockito stands in
        // for the predicate evaluation here).
        whenever(pendingRepo.findActiveByUserId(eq(userId), any())).thenReturn(null)

        val result = service.cancelActiveChange(user)

        assertEquals(PhoneManagementService.CancelOutcome.NoActive, result)
        // Counter recorded "noop" (not "rejected") — review MEDIUM closure.
        assertEquals(
            1.0,
            meterRegistry.counter("phone.management.action", "action", "change_cancel", "result", "noop").count(),
        )
    }
}
