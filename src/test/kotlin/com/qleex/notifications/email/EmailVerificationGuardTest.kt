package com.qleex.notifications.email

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.content.LegalProperties
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * Behavioural contract for [EmailVerificationGuard]:
 *  - Cohort gate honoured (default OFF means no DB hit, no throw).
 *  - In-cohort + missing email → throws EMAIL_REQUIRED_FOR_BOOKING with reason=MISSING + CTA.
 *  - In-cohort + suppressed email → throws EMAIL_REQUIRED_FOR_BOOKING with reason=SUPPRESSED + CTA.
 *  - In-cohort + verified non-suppressed → returns silently.
 *  - Cache: second call within TTL hits the cache (no second DB read).
 *  - Cache: invalidate(userId) drops the entry → next call re-queries.
 *  - Cache: empty result is cached too (Optional.empty path) — phone-only retries are fast.
 */
class EmailVerificationGuardTest {

    private val identityRepo: UserAuthIdentityRepository = org.mockito.kotlin.mock()
    private val suppressionService: EmailSuppressionService = org.mockito.kotlin.mock()
    private val rolloutGate = EmailRolloutGate()
    private val appUrls = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )
    private val legal = LegalProperties(supportEmail = "support@qleex.com")
    private val meterRegistry = SimpleMeterRegistry()

    private val user = testUser(
        id = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        role = Role.CLIENT,
    )

    /**
     * Two property fixtures — OFF (PR-6 default, nobody in cohort) and FULL
     * (rollout=100, everyone in cohort). Tests select per-case.
     */
    private val propsOff = EmailRequiredForBookingProperties(enabled = false)
    private val propsFull = EmailRequiredForBookingProperties(enabled = true, rolloutPercent = 100)

    private fun guard(props: EmailRequiredForBookingProperties = propsFull) = EmailVerificationGuard(
        userAuthIdentityRepository = identityRepo,
        emailSuppressionService = suppressionService,
        emailRolloutGate = rolloutGate,
        requiredForBookingProperties = props,
        appUrlProperties = appUrls,
        legalProperties = legal,
        meterRegistry = meterRegistry,
    )

    private fun verifiedIdentity(addr: String) = UserAuthIdentity(
        user = user,
        provider = AuthProvider.EMAIL,
        providerUserId = addr,
        verified = true,
    )

    @BeforeEach
    fun setUp() {
        // Default: nobody is suppressed unless a test overrides.
        whenever(suppressionService.isSuppressed(any())).thenReturn(false)
    }

    // ── cohort gate ──────────────────────────────────────────────────────────

    @Test
    fun `OFF cohort — returns immediately, no DB hit, no suppression check`() {
        guard(propsOff).requireForBooking(user)

        verify(identityRepo, never()).findFirstByUserIdAndProviderAndVerifiedTrue(any(), any())
        verify(suppressionService, never()).isSuppressed(any())
    }

    // ── happy path ──────────────────────────────────────────────────────────

    @Test
    fun `IN cohort + verified non-suppressed — returns silently, increments outcome=ok`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedIdentity("alice@example.com"))

        guard().requireForBooking(user)

        verify(suppressionService).isSuppressed(eq("alice@example.com"))
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.verification.guard", "surface", "booking", "outcome", "ok",
            ).count(),
        )
    }

    // ── missing email ───────────────────────────────────────────────────────

    @Test
    fun `IN cohort + no verified email — throws EMAIL_REQUIRED_FOR_BOOKING with reason=MISSING + CTA`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            guard().requireForBooking(user)
        }
        assertEquals(ErrorCode.EMAIL_REQUIRED_FOR_BOOKING, ex.errorCode)
        assertEquals("ADD_EMAIL", ex.details?.get("action"))
        assertEquals("MISSING", ex.details?.get("reason"))
        assertEquals("https://qleex.com/profile/email/add", ex.details?.get("addEmailUrl"))
        assertEquals("support@qleex.com", ex.details?.get("supportEmail"))

        // Suppression service NOT called when no email exists at all.
        verify(suppressionService, never()).isSuppressed(any())
    }

    // ── suppressed email ────────────────────────────────────────────────────

    @Test
    fun `IN cohort + suppressed email — throws EMAIL_REQUIRED_FOR_BOOKING with reason=SUPPRESSED + CTA`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedIdentity("bounced@example.com"))
        whenever(suppressionService.isSuppressed(eq("bounced@example.com"))).thenReturn(true)

        val ex = assertThrows(BusinessRuleException::class.java) {
            guard().requireForBooking(user)
        }
        assertEquals(ErrorCode.EMAIL_REQUIRED_FOR_BOOKING, ex.errorCode)
        assertEquals("SUPPRESSED", ex.details?.get("reason"))
        assertEquals("https://qleex.com/profile/email/add", ex.details?.get("addEmailUrl"))
    }

    // ── cache ───────────────────────────────────────────────────────────────

    @Test
    fun `cache — two consecutive calls within TTL hit DB only once`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedIdentity("alice@example.com"))

        val g = guard()
        g.requireForBooking(user)
        g.requireForBooking(user)

        verify(identityRepo, times(1))
            .findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL))
        // Suppression check IS called both times — it's intentionally outside the cache so a
        // freshly-suppressed address blocks the next booking without waiting for TTL expiry.
        verify(suppressionService, times(2)).isSuppressed(eq("alice@example.com"))
    }

    @Test
    fun `cache — empty result is cached too (Optional empty path)`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(null)

        val g = guard()
        // Both calls throw MISSING; both must increment the metric, but DB is queried only once.
        runCatching { g.requireForBooking(user) }
        runCatching { g.requireForBooking(user) }

        verify(identityRepo, times(1))
            .findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL))
        assertEquals(
            2.0,
            meterRegistry.counter(
                "email.verification.guard", "surface", "booking", "outcome", "missing",
            ).count(),
        )
    }

    @Test
    fun `cache — invalidate drops the entry, next call re-queries DB`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedIdentity("alice@example.com"))

        val g = guard()
        g.requireForBooking(user)
        g.invalidate(user.id!!)
        g.requireForBooking(user)

        verify(identityRepo, times(2))
            .findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL))
    }

    // ── null user-id contract ──────────────────────────────────────────────

    @Test
    fun `null user-id — gate short-circuits, no throw, no DB hit`() {
        // EmailRolloutGate.isInCohort returns false on null id (gate-level defence).
        // Guard relies on this contract — `BookingService.createBooking` separately
        // calls requireNotNull(client.id) immediately AFTER the guard, so an unsaved
        // user is rejected by BookingService one statement later. The guard itself
        // is intentionally a no-op here: violating the gate's contract would fail
        // the checkNotNull in requireForBooking, signalling the gate semantics
        // changed and the wiring needs re-thinking.
        val fresh = com.qleex.users.entity.User(role = Role.CLIENT)

        guard().requireForBooking(fresh)

        verify(identityRepo, never()).findFirstByUserIdAndProviderAndVerifiedTrue(any(), any())
    }

    // ── lookup helper used by future payment guard ─────────────────────────

    @Test
    fun `getVerifiedEmail — returns email when present, null when absent`() {
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(user.id!!), eq(AuthProvider.EMAIL)))
            .thenReturn(verifiedIdentity("alice@example.com"))

        assertEquals("alice@example.com", guard().getVerifiedEmail(user.id!!))

        val absentId = UUID.randomUUID()
        whenever(identityRepo.findFirstByUserIdAndProviderAndVerifiedTrue(eq(absentId), eq(AuthProvider.EMAIL)))
            .thenReturn(null)
        assertNull(guard().getVerifiedEmail(absentId))
    }
}
