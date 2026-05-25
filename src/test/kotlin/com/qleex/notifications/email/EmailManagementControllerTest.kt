package com.qleex.notifications.email

import com.qleex.auth.ReAuthService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import com.qleex.security.ClientIpResolver
import com.qleex.security.TurnstileActions
import com.qleex.security.TurnstileService
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.mock.web.MockHttpServletRequest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * PR-8 anti-abuse ordering contract for [EmailManagementController]. The
 * sequence Turnstile → AbuseDetector → service is the security ordering — a
 * regression that runs detector before Turnstile would let a bot probe the
 * detector behaviour without proof-of-humanness, and one that runs the
 * service before either gate would defeat the entire defence.
 *
 * Plain mock-based test (not @WebMvcTest) — the ordering and bean-wiring
 * are the surface under test, not Spring's HTTP routing.
 */
class EmailManagementControllerTest {

    private val service: EmailManagementService = mock()
    private val reAuthService: ReAuthService = mock()
    private val lifecycleEmailService: LifecycleEmailService = mock()
    private val turnstileService: TurnstileService = mock()
    private val emailAbuseDetector: EmailAbuseDetector = mock()
    private val emailDomainSignupThrottle: EmailDomainSignupThrottle = mock()
    private val emailIpBlockSignupThrottle: EmailIpBlockSignupThrottle = mock()
    private val emailDisposableDomainBlocklist: EmailDisposableDomainBlocklist = mock()
    private val clientIpResolver: ClientIpResolver = mock()

    private val managementProps = EmailManagementProperties(enabled = true)
    private val unsubscribeProps = UnsubscribeProperties(secret = "test-secret-min-32-bytes-base64-pad", tokenTtlDays = 30)
    private val appUrls = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )
    @Suppress("UnusedPrivateProperty")
    private val unused = unsubscribeProps // EmailManagementController doesn't take it directly; service does

    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-14T12:00:00Z"), ZoneOffset.UTC)
    private val user = testUser(id = UUID.fromString("11111111-1111-1111-1111-111111111111"))

    private val controller = EmailManagementController(
        service = service,
        reAuthService = reAuthService,
        lifecycleEmailService = lifecycleEmailService,
        managementProperties = managementProps,
        appUrlProperties = appUrls,
        turnstileService = turnstileService,
        emailAbuseDetector = emailAbuseDetector,
        emailDomainSignupThrottle = emailDomainSignupThrottle,
        emailIpBlockSignupThrottle = emailIpBlockSignupThrottle,
        emailDisposableDomainBlocklist = emailDisposableDomainBlocklist,
        clientIpResolver = clientIpResolver,
        clock = clock,
    )

    @BeforeEach
    fun setUp() {
        whenever(clientIpResolver.resolve(any())).thenReturn("203.0.113.5")
    }

    private fun req(): MockHttpServletRequest = MockHttpServletRequest("POST", "/api/v1/app/me/email/add").apply {
        addHeader("Authorization", "Bearer test-token")
    }

    // ── add ──────────────────────────────────────────────────────────────────

    @Test
    fun `add — Turnstile fails → all downstream layers never reached`() {
        whenever(turnstileService.verify(eq("bad-token"), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.add(user, EmailAddRequestDto(email = "a@example.com"), "bad-token", req())
        }
        assertEquals(ErrorCode.EMAIL_TURNSTILE_FAILED, ex.errorCode)

        verify(emailDisposableDomainBlocklist, never()).recordAndCheck(any())
        verify(emailIpBlockSignupThrottle, never()).recordAndCheck(any(), any())
        verify(emailDomainSignupThrottle, never()).recordAndCheck(any())
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(service, never()).requestAdd(any(), any())
    }

    @Test
    fun `add — disposable-domain blocked → ip-block + domain + detector + service never reached (PR-35 §9-3 row 5)`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)
        whenever(emailDisposableDomainBlocklist.recordAndCheck(eq("a@mailinator.com")))
            .thenThrow(BusinessRuleException("disposable", ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.add(user, EmailAddRequestDto(email = "a@mailinator.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_DISPOSABLE_DOMAIN_BLOCKED, ex.errorCode)

        // Cheapest-reject-first: disposable check goes before any Redis,
        // so neither throttle nor detector nor service fire.
        verify(emailIpBlockSignupThrottle, never()).recordAndCheck(any(), any())
        verify(emailDomainSignupThrottle, never()).recordAndCheck(any())
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(service, never()).requestAdd(any(), any())
    }

    @Test
    fun `add — ip-block throttle freezes → domain throttle + detector + service never reached (PR-34 §9-3 row 4)`() {
        // PR-34: per-/24 IP-block throttle inserted BETWEEN Turnstile and
        // per-domain. Cheapest-reject-first — /24 key has lower cardinality
        // than per-domain (256 IPs per bucket vs one per signup).
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)
        whenever(emailIpBlockSignupThrottle.recordAndCheck(any(), eq("a@example.com")))
            .thenThrow(BusinessRuleException("ip-block throttled", ErrorCode.EMAIL_IP_BLOCK_THROTTLED))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.add(user, EmailAddRequestDto(email = "a@example.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_IP_BLOCK_THROTTLED, ex.errorCode)

        // Disposable-blocklist fired BEFORE ip-block (ordering invariant).
        verify(emailDisposableDomainBlocklist).recordAndCheck(eq("a@example.com"))
        verify(emailDomainSignupThrottle, never()).recordAndCheck(any())
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(service, never()).requestAdd(any(), any())
    }

    @Test
    fun `add — domain throttle freezes → per-user detector + service never reached (PR-30 §9-2)`() {
        // Cheapest-reject-first: domain throttle fires BEFORE the per-user
        // detector so a flooded non-exempt domain doesn't waste the
        // per-user Redis hit.
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)
        whenever(emailDomainSignupThrottle.recordAndCheck(eq("a@example.com")))
            .thenThrow(BusinessRuleException("domain throttled", ErrorCode.EMAIL_DOMAIN_THROTTLED))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.add(user, EmailAddRequestDto(email = "a@example.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_DOMAIN_THROTTLED, ex.errorCode)

        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(service, never()).requestAdd(any(), any())
    }

    @Test
    fun `add — abuse detector freezes → service never reached`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)
        whenever(emailAbuseDetector.recordAndCheck(eq(user.id!!), eq("a@example.com")))
            .thenThrow(BusinessRuleException("frozen", ErrorCode.EMAIL_ABUSE_FROZEN))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.add(user, EmailAddRequestDto(email = "a@example.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_ABUSE_FROZEN, ex.errorCode)

        verify(service, never()).requestAdd(any(), any())
    }

    @Test
    fun `add — happy path fires 6-step chain in order (Turnstile, disposable, ip-block, domain, detector, service)`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)

        controller.add(user, EmailAddRequestDto(email = "a@example.com"), "ok-token", req())

        // The ordering invariant — verifies cheapest-reject-first chain.
        // Turnstile (no Redis) → disposable-blocklist (in-memory set) →
        // ip-block-throttle (per-/24 Redis) → domain-throttle (per-domain
        // Redis) → per-user detector (per-user Redis) → service. PR-35
        // §9.3 row 5 inserts the disposable-blocklist between Turnstile and
        // ip-block (in-memory check is cheaper than any Redis round-trip).
        inOrder(
            turnstileService,
            emailDisposableDomainBlocklist,
            emailIpBlockSignupThrottle,
            emailDomainSignupThrottle,
            emailAbuseDetector,
            service,
        ).apply {
            verify(turnstileService).verify(eq("ok-token"), eq("203.0.113.5"), eq(TurnstileActions.EMAIL_ADD_REQUEST))
            verify(emailDisposableDomainBlocklist).recordAndCheck(eq("a@example.com"))
            verify(emailIpBlockSignupThrottle).recordAndCheck(eq("203.0.113.5"), eq("a@example.com"))
            verify(emailDomainSignupThrottle).recordAndCheck(eq("a@example.com"))
            verify(emailAbuseDetector).recordAndCheck(eq(user.id!!), eq("a@example.com"))
            verify(service).requestAdd(eq(user), eq("a@example.com"))
        }
    }

    // ── change-request ───────────────────────────────────────────────────────

    @Test
    fun `change-request — Turnstile fails → all downstream layers never reached`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_CHANGE_REQUEST))).thenReturn(false)

        assertThrows(BusinessRuleException::class.java) {
            controller.changeRequest(user, EmailChangeRequestDto(newEmail = "new@example.com"), "bad-token", req())
        }

        verify(emailDisposableDomainBlocklist, never()).recordAndCheck(any())
        verify(emailIpBlockSignupThrottle, never()).recordAndCheck(any(), any())
        verify(emailDomainSignupThrottle, never()).recordAndCheck(any())
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        // requireStepUp has 3 args (token, userId, maxAge with default) — Kotlin
        // default-value forwarding turns into a 3-arg JVM signature, so all
        // matchers must be present.
        verify(reAuthService, never()).requireStepUp(any(), any(), any())
        verify(service, never()).requestChange(any(), any())
    }

    @Test
    fun `change-request — ip-block throttle freezes → domain + detector + step-up + service never reached (PR-34 §9-3 row 4)`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_CHANGE_REQUEST))).thenReturn(true)
        whenever(emailIpBlockSignupThrottle.recordAndCheck(any(), eq("new@example.com")))
            .thenThrow(BusinessRuleException("ip-block throttled", ErrorCode.EMAIL_IP_BLOCK_THROTTLED))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.changeRequest(user, EmailChangeRequestDto(newEmail = "new@example.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_IP_BLOCK_THROTTLED, ex.errorCode)

        // Disposable-blocklist fired BEFORE ip-block (cheapest-reject-first
        // chain — in-memory check beats Redis). Asserting it ran rather than
        // `never()` documents the ordering invariant.
        verify(emailDisposableDomainBlocklist).recordAndCheck(eq("new@example.com"))
        verify(emailDomainSignupThrottle, never()).recordAndCheck(any())
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(reAuthService, never()).requireStepUp(any(), any(), any())
        verify(service, never()).requestChange(any(), any())
    }

    @Test
    fun `change-request — domain throttle freezes → detector + step-up + service never reached (PR-30 §9-2)`() {
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_CHANGE_REQUEST))).thenReturn(true)
        whenever(emailDomainSignupThrottle.recordAndCheck(eq("new@example.com")))
            .thenThrow(BusinessRuleException("domain throttled", ErrorCode.EMAIL_DOMAIN_THROTTLED))

        val ex = assertThrows(BusinessRuleException::class.java) {
            controller.changeRequest(user, EmailChangeRequestDto(newEmail = "new@example.com"), "ok-token", req())
        }
        assertEquals(ErrorCode.EMAIL_DOMAIN_THROTTLED, ex.errorCode)

        // Step-up MUST NOT fire if throttle blocked — otherwise a frozen
        // attacker probes the step-up surface to learn timing.
        verify(emailAbuseDetector, never()).recordAndCheck(any(), any())
        verify(reAuthService, never()).requireStepUp(any(), any(), any())
        verify(service, never()).requestChange(any(), any())
    }

    @Test
    fun `change-request — distinct Turnstile action prevents add-token replay`() {
        // A token issued for EMAIL_ADD_REQUEST must not pass change-request gate.
        // Mock returns false specifically for ADD action and true for CHANGE — verifies
        // the controller passes the right action constant for THIS endpoint.
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_ADD_REQUEST))).thenReturn(true)
        whenever(turnstileService.verify(any(), any(), eq(TurnstileActions.EMAIL_CHANGE_REQUEST))).thenReturn(false)

        assertThrows(BusinessRuleException::class.java) {
            controller.changeRequest(user, EmailChangeRequestDto(newEmail = "new@example.com"), "ok-token-for-add", req())
        }

        // Verifies the controller asked Turnstile about CHANGE (the right action), not ADD.
        verify(turnstileService).verify(any(), any(), eq(TurnstileActions.EMAIL_CHANGE_REQUEST))
    }
}
