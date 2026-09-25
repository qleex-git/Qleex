package com.qleex.notifications.email

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpIssue
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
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
 * High-value behavioural tests for [EmailManagementService]. Covers the four
 * failure modes that matter for security:
 *  - already-attached email (must not allow second add)
 *  - email taken by another user (race-resolved via DataIntegrityViolation)
 *  - active pending change (refuse second concurrent)
 *  - revert single-use (consume returns 0 → expired)
 *
 * Plus the happy paths for add/verify-add/request-change/confirm-change/revert
 * to lock the behavioural contract before we wire frontend.
 */
class EmailManagementServiceTest {

    private val now: Instant = Instant.parse("2026-05-14T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val identityRepo: UserAuthIdentityRepository = mock()
    private val pendingRepo: PendingEmailChangeRepository = mock()
    private val otpService: OtpCodeService = mock()
    private val lifecycleEmail: LifecycleEmailService = mock()
    private val auditService: AuditService = mock()
    private val emailVerificationGuard: EmailVerificationGuard = mock()
    private val suspiciousActivitySignals: SuspiciousActivitySignals = mock()
    // Fresh registry per test (set inside @BeforeEach below) — Micrometer
    // counters are cumulative within a single registry instance, so a class-
    // level `val` shared across tests would let counter assertions silently
    // accumulate from earlier tests (order-dependent failure). PR-11 review.
    private lateinit var meterRegistry: io.micrometer.core.instrument.simple.SimpleMeterRegistry
    private val managementProps = EmailManagementProperties(
        enabled = true,
        changeCooldownHours = 48,
        revertWindowHours = 24,
        otpTtlSeconds = 300,
    )
    private val unsubscribeProps = UnsubscribeProperties(
        secret = "test-secret-min-32-bytes-base64-pad",
        tokenTtlDays = 30,
    )

    private lateinit var service: EmailManagementService
    private val user = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000aa"))

    @BeforeEach
    fun setUp() {
        meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()
        // OTP-send path now inspects the DeliveryResult (requireSentIfRetryable).
        whenever(lifecycleEmail.sendEmailAddVerify(any(), any(), any(), anyOrNull())).thenReturn(com.qleex.notifications.delivery.DeliveryResult.Sent())
        whenever(lifecycleEmail.sendEmailChangeOtp(any(), any(), any(), anyOrNull())).thenReturn(com.qleex.notifications.delivery.DeliveryResult.Sent())
        service = EmailManagementService(
            identityRepo, pendingRepo, otpService, lifecycleEmail, auditService,
            managementProps, unsubscribeProps, emailVerificationGuard, clock,
            meterRegistry = meterRegistry,
            suspiciousActivitySignals = suspiciousActivitySignals,
        )
    }

    private fun verifiedEmail(addr: String): UserAuthIdentity = UserAuthIdentity(
        user = user,
        provider = AuthProvider.EMAIL,
        providerUserId = addr,
        verified = true,
        accountContext = AccountContext.CLIENT,
    )

    // ── add ──────────────────────────────────────────────────────────────────

    @Test
    fun `requestAdd happy — generates OTP and sends verify email`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_ADD))
            .thenReturn(OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestAdd(user, "new@example.com")

        verify(lifecycleEmail).sendEmailAddVerify(eq("new@example.com"), any(), eq("123456"), anyOrNull())
        // PR-11 — pin the success counter at the same exit point. A regression that
        // moves the recordAction call OUT of the instrument wrapper would silently
        // stop emitting the metric the rollout dashboards depend on.
        assertEquals(
            1.0,
            meterRegistry.counter("email.management.action", "action", "add_request", "result", "success").count(),
        )
    }

    @Test
    fun `PR-11 — requestAdd rejected path increments result=rejected counter`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))

        assertThrows(BusinessRuleException::class.java) { service.requestAdd(user, "new@example.com") }

        // The instrument() helper maps BusinessRuleException → result=rejected
        // automatically. If the wrapper is removed and the throw path bypasses
        // the counter, this assertion fails.
        assertEquals(
            1.0,
            meterRegistry.counter("email.management.action", "action", "add_request", "result", "rejected").count(),
        )
    }

    @Test
    fun `requestAdd refuses when user already has verified email — must use change flow`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(verifiedEmail("old@example.com"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(user, "new@example.com")
        }
        assertEquals(ErrorCode.EMAIL_ALREADY_VERIFIED, ex.errorCode)
        verify(otpService, never()).generate(any(), any())
    }

    @Test
    fun `requestAdd refuses when email already taken by another verified user`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)
        // Another user owns this address.
        val otherIdentity = UserAuthIdentity(
            user = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000bb")),
            provider = AuthProvider.EMAIL,
            providerUserId = "taken@example.com",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "taken@example.com")).thenReturn(otherIdentity)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestAdd(user, "taken@example.com")
        }
        assertEquals(ErrorCode.EMAIL_ALREADY_TAKEN, ex.errorCode)
    }

    @Test
    fun `verifyAdd happy — saves new EMAIL identity`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)
        whenever(otpService.verify("new@example.com", OtpType.EMAIL_ADD, "123456")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)

        service.verifyAdd(user, "new@example.com", "123456")

        val captured = argumentCaptor<UserAuthIdentity>()
        verify(identityRepo).save(captured.capture())
        assertEquals("new@example.com", captured.firstValue.providerUserId)
        assertTrue(captured.firstValue.verified)
        assertEquals(AuthProvider.EMAIL, captured.firstValue.provider)
    }

    @Test
    fun `verifyAdd refuses when OTP wrong`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)
        whenever(otpService.verify(any(), any(), any())).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.verifyAdd(user, "new@example.com", "wrong0")
        }
        assertEquals(ErrorCode.OTP_MAX_ATTEMPTS, ex.errorCode)
        verify(identityRepo, never()).save(any())
    }

    @Test
    fun `verifyAdd handles parallel-save race via DataIntegrityViolation → EMAIL_ALREADY_TAKEN`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)
        whenever(otpService.verify(any(), any(), any())).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(any(), any())).thenReturn(null)
        whenever(identityRepo.save(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("uq_identity violation"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.verifyAdd(user, "race@example.com", "123456")
        }
        assertEquals(ErrorCode.EMAIL_ALREADY_TAKEN, ex.errorCode)
    }

    // ── change ───────────────────────────────────────────────────────────────

    @Test
    fun `requestChange refuses without current email`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "new@example.com")
        }
        assertEquals(ErrorCode.EMAIL_NO_VERIFIED_IDENTITY, ex.errorCode)
    }

    @Test
    fun `requestChange refuses inside 48h cooldown`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        // Last change was 24h ago → still inside 48h cooldown.
        val recentChange = PendingEmailChange(
            user = user,
            oldEmail = "previous@example.com",
            newEmail = "old@example.com",
            revertTokenHash = "irrelevant",
            oldEmailAlertSentAt = now.minusSeconds(24 * 3600),
            revertExpiresAt = now,
            createdAt = now.minusSeconds(24 * 3600),
            finalizedAt = now,
        )
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(listOf(recentChange))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "new@example.com")
        }
        assertEquals(ErrorCode.EMAIL_CHANGE_COOLDOWN, ex.errorCode)
    }

    @Test
    fun `requestChange refuses when active pending change exists`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(
            PendingEmailChange(
                user = user,
                oldEmail = "old@example.com",
                newEmail = "midflight@example.com",
                revertTokenHash = "h",
                oldEmailAlertSentAt = now.minusSeconds(60),
                revertExpiresAt = now.plusSeconds(86_400),
            ),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.requestChange(user, "new@example.com")
        }
        assertEquals(ErrorCode.EMAIL_CHANGE_PENDING, ex.errorCode)
    }

    @Test
    fun `requestChange audits SUSPICIOUS_EMAIL_CHANGE_AFTER_PASSWORD when password changed inside the 5-min window (PR-33 §9-3)`() {
        // Attacker hijacks a session, sets a new password, then changes the
        // recovery email to lock the victim out. The detector emits — but
        // DOES NOT block — the flow; the change request still proceeds.
        user.passwordChangedAt = now.minusSeconds(3 * 60)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        // Use ArgumentCaptor on `action` to identify which call we want without
        // hitting Mockito's "all-or-none matchers" rule on the 9-arg signature.
        val actionCaptor = org.mockito.kotlin.argumentCaptor<String>()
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
        // Both audit rows fire: the suspicious-pattern detector AND the regular
        // EMAIL_CHANGE_REQUESTED row.
        //
        // Order is LOAD-BEARING — SUSPICIOUS must precede EMAIL_CHANGE_REQUESTED.
        // The detector runs before `otpCodeService.generate` (so the alert reaches
        // ops before an OTP lands in the attacker's inbox — PR-33 review HIGH-1),
        // and EMAIL_CHANGE_REQUESTED logs at the bottom of requestChange after
        // the OTP is issued. A reviewer flipping to `containsExactlyInAnyOrder`
        // would silently erase this invariant.
        assertEquals(listOf("SUSPICIOUS_EMAIL_CHANGE_AFTER_PASSWORD", "EMAIL_CHANGE_REQUESTED"), actionCaptor.allValues)
        assertEquals(
            1.0,
            meterRegistry.counter("email.suspicious_pattern", "pattern", "email_change_after_password").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit suspicious-pattern when password change was 10 min ago`() {
        // Outside the 5-min window — legitimate user has had time to think.
        user.passwordChangedAt = now.minusSeconds(10 * 60)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        // Exactly one audit fired — the regular EMAIL_CHANGE_REQUESTED row.
        val actionCaptor = org.mockito.kotlin.argumentCaptor<String>()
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
        assertEquals("EMAIL_CHANGE_REQUESTED", actionCaptor.firstValue)
        assertEquals(
            0.0,
            meterRegistry.counter("email.suspicious_pattern", "pattern", "email_change_after_password").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit suspicious-pattern when passwordChangedAt is null`() {
        // Account predates password-change tracking, or never set a password
        // (OAuth/OTP-only). No signal — skip silently.
        user.passwordChangedAt = null
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        val actionCaptor = org.mockito.kotlin.argumentCaptor<String>()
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
        assertEquals("EMAIL_CHANGE_REQUESTED", actionCaptor.firstValue)
    }

    @Test
    fun `requestChange audits SUSPICIOUS_EMAIL_CHANGE_AFTER_DEVICE_CHANGE when device-change inside the 10-min window (PR-36 §9-3 row 2)`() {
        // Attacker takes over an account from a new device (perhaps with
        // a stolen refresh token), then immediately rotates the recovery
        // email. The detector emits — but does NOT block — the flow.
        user.passwordChangedAt = null
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(user.id!!)).thenReturn(now.minusSeconds(3 * 60))
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        val actionCaptor = org.mockito.kotlin.argumentCaptor<String>()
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
        // Ordering invariant — LOAD-BEARING per PR-33 review HIGH-1:
        // suspicious-pattern audits MUST precede EMAIL_CHANGE_REQUESTED so
        // the alert lands before the legitimate-looking row. Assert the
        // invariant directly rather than the full list — a future fixture
        // change that enables the PR-33 password detector would add a
        // third entry; the exact-list assertion would fail with a diff
        // that gives no hint about the interloper. PR-36 review MED-2.
        // (PR-33's analogous test still uses assertEquals(listOf(...))
        // — intentionally not retroactively normalised here.)
        val values = actionCaptor.allValues
        org.junit.jupiter.api.Assertions.assertEquals("EMAIL_CHANGE_REQUESTED", values.last())
        org.junit.jupiter.api.Assertions.assertTrue(
            values.dropLast(1).contains("SUSPICIOUS_EMAIL_CHANGE_AFTER_DEVICE_CHANGE"),
            "expected SUSPICIOUS_..._AFTER_DEVICE_CHANGE to fire before EMAIL_CHANGE_REQUESTED, got: $values",
        )
        assertEquals(
            1.0,
            meterRegistry.counter("email.suspicious_pattern", "pattern", "email_change_after_device_change").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit device-change suspicious-pattern when last device-change was 15 min ago`() {
        user.passwordChangedAt = null
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(user.id!!)).thenReturn(now.minusSeconds(15 * 60))
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        assertEquals(
            0.0,
            meterRegistry.counter("email.suspicious_pattern", "pattern", "email_change_after_device_change").count(),
        )
    }

    @Test
    fun `requestChange does NOT emit device-change suspicious-pattern when signals marker is absent`() {
        // Either the user has had no recent new-device login, OR the
        // signals service / Redis is unavailable. Both cases surface as
        // `lastNewDeviceLoginAt == null` — fail-OPEN behavior.
        user.passwordChangedAt = null
        whenever(suspiciousActivitySignals.lastNewDeviceLoginAt(user.id!!)).thenReturn(null)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("old@example.com"))
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        whenever(pendingRepo.findLatestByUserId(eq(user.id!!), any<PageRequest>())).thenReturn(emptyList())
        whenever(pendingRepo.findActiveByUserId(user.id!!)).thenReturn(null)
        whenever(otpService.generate("new@example.com", OtpType.EMAIL_CHANGE))
            .thenReturn(com.qleex.auth.otp.OtpIssue(otpId = UUID.randomUUID(), code = "123456", expiresAt = now.plusSeconds(300)))

        service.requestChange(user, "new@example.com")

        assertEquals(
            0.0,
            meterRegistry.counter("email.suspicious_pattern", "pattern", "email_change_after_device_change").count(),
        )
    }

    @Test
    fun `confirmChange happy — swaps identity and persists pending row with revert token`() {
        val identity = verifiedEmail("old@example.com")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(identity)
        whenever(otpService.verify("new@example.com", OtpType.EMAIL_CHANGE, "123456")).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)

        val outcome = service.confirmChange(user, "new@example.com", "123456")

        assertEquals("old@example.com", outcome.oldEmail)
        assertEquals("new@example.com", outcome.newEmail)
        assertNotNull(outcome.revertToken)
        // Revert token MUST contain a dot — base64url(payload).base64url(sig) shape.
        assertTrue(outcome.revertToken.contains("."), "revert token should be base64url.base64url shape")

        // Identity providerUserId is now the new address.
        assertEquals("new@example.com", identity.providerUserId)
        verify(identityRepo).save(identity)

        val pendingCaptor = argumentCaptor<PendingEmailChange>()
        verify(pendingRepo).save(pendingCaptor.capture())
        assertEquals("old@example.com", pendingCaptor.firstValue.oldEmail)
        assertEquals("new@example.com", pendingCaptor.firstValue.newEmail)
        // revert window anchored to now (= alert-sent time), 24h forward
        assertEquals(now.plusSeconds(24 * 3600), pendingCaptor.firstValue.revertExpiresAt)
    }

    // ── revert ───────────────────────────────────────────────────────────────

    @Test
    fun `executeRevert atomically consumes single-use token → identity rolled back`() {
        // Build a token via service to get the right HMAC signature.
        val identity = verifiedEmail("old@example.com")
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(identity)
        whenever(otpService.verify(any(), any(), any())).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        val token = service.confirmChange(user, "new@example.com", "123456").revertToken

        // Now identity is "new@example.com". Stub repo for revert path.
        val pending = PendingEmailChange(
            user = user,
            oldEmail = "old@example.com",
            newEmail = "new@example.com",
            revertTokenHash = "irrelevant", // findActiveRevertable mock doesn't validate hash
            oldEmailAlertSentAt = now,
            revertExpiresAt = now.plusSeconds(24 * 3600),
        )
        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(pending)
        whenever(pendingRepo.consumeRevertAtomic(any(), any())).thenReturn(1) // first call wins
        // Identity lookup for rollback returns the same identity (now mutated to new@).
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(identity)

        val outcome = service.executeRevert(token)
        assertTrue(outcome is EmailManagementService.RevertOutcome.Reverted, "expected Reverted, got $outcome")

        // Identity rolled back to old.
        assertEquals("old@example.com", identity.providerUserId)
    }

    @Test
    fun `executeRevert second call returns Expired — single-use guarantee`() {
        // Fresh service for clean state.
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(verifiedEmail("old@example.com"))
        whenever(otpService.verify(any(), any(), any())).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        val token = service.confirmChange(user, "new@example.com", "123456").revertToken

        // First call: consumeRevertAtomic returns 1 (success).
        // Second call: returns 0 (already consumed).
        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(
            PendingEmailChange(
                user = user, oldEmail = "old@example.com", newEmail = "new@example.com",
                revertTokenHash = "h", oldEmailAlertSentAt = now,
                revertExpiresAt = now.plusSeconds(86_400),
            ),
        )
        whenever(pendingRepo.consumeRevertAtomic(any(), any())).thenReturn(1).thenReturn(0)
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL))
            .thenReturn(verifiedEmail("new@example.com"))

        val first = service.executeRevert(token)
        val second = service.executeRevert(token)

        assertTrue(first is EmailManagementService.RevertOutcome.Reverted)
        assertSame(EmailManagementService.RevertOutcome.Expired, second)
    }

    @Test
    fun `executeRevert with tampered token returns Invalid`() {
        val outcome = service.executeRevert("tampered.signature")
        assertSame(EmailManagementService.RevertOutcome.Invalid, outcome)
    }

    @Test
    fun `PR-11 — executeRevert tampered token tags result=tampered (separate from rejected)`() {
        // Pin the security-monitoring contract: tampered tokens MUST emit a
        // distinct tag value so the EmailRevertTamperingSpike alert can fire
        // without false-positives from legit-stale-link clicks (which tag as
        // result=rejected via the Expired branch).
        service.executeRevert("tampered.signature")

        assertEquals(
            1.0,
            meterRegistry.counter("email.management.action", "action", "revert_execute", "result", "tampered").count(),
        )
        assertEquals(
            0.0,
            meterRegistry.counter("email.management.action", "action", "revert_execute", "result", "rejected").count(),
            "Tampered tokens must NOT increment the generic rejected counter — splits would re-conflate the security signal",
        )
    }

    @Test
    fun `PR-11 — lookupRevert tampered token tags result=tampered`() {
        // Mirror of the executeRevert tampered test for the GET-render path.
        // Both endpoints share the surface and need parallel attacker-probing
        // visibility.
        service.lookupRevert("tampered.signature")

        assertEquals(
            1.0,
            meterRegistry.counter("email.management.action", "action", "revert_lookup", "result", "tampered").count(),
        )
        // Negative assertion (parity with executeRevert tampered test) — a
        // regression that emits BOTH tags on a single tampered call would
        // re-conflate the security signal that MED-1 split.
        assertEquals(
            0.0,
            meterRegistry.counter("email.management.action", "action", "revert_lookup", "result", "rejected").count(),
            "Tampered tokens must NOT also increment the generic rejected counter",
        )
    }

    @Test
    fun `lookupRevert valid — returns Renderable with masked new email`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(user.id!!, AuthProvider.EMAIL)).thenReturn(verifiedEmail("old@example.com"))
        whenever(otpService.verify(any(), any(), any())).thenReturn(true)
        whenever(identityRepo.findByProviderAndProviderUserId(AuthProvider.EMAIL, "new@example.com")).thenReturn(null)
        val token = service.confirmChange(user, "new@example.com", "123456").revertToken

        whenever(pendingRepo.findActiveRevertable(any(), any())).thenReturn(
            PendingEmailChange(
                user = user, oldEmail = "old@example.com", newEmail = "new@example.com",
                revertTokenHash = "h", oldEmailAlertSentAt = now,
                revertExpiresAt = now.plusSeconds(86_400),
            ),
        )

        val r = service.lookupRevert(token)
        assertTrue(r is EmailManagementService.RevertLookup.Renderable)
        r as EmailManagementService.RevertLookup.Renderable
        // Masked: first char + *** + @domain
        assertEquals("n***@example.com", r.maskedNewEmail)
    }

    @Test
    fun `maskEmail edge cases`() {
        assertEquals("a***@example.com", service.maskEmail("a@example.com"))
        assertEquals("u***@example.com", service.maskEmail("user.name@example.com"))
        // Malformed (no @) returns placeholder
        assertEquals("***", service.maskEmail("notanemail"))
    }
}
