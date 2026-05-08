package com.qleex.notifications.unsubscribe

import com.qleex.notifications.unsubscribe.UnsubscribeTokenService.VerifyResult
import com.qleex.retention.enums.SuppressionCategory
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.http.HttpStatus
import java.time.Instant
import java.util.UUID

/**
 * Pins the RFC 8058 one-click unsubscribe controller contract: token-failure modes return 400
 * with no opt-out applied, valid tokens trigger an idempotent apply with the source tag set
 * correctly, and metric tags split outcomes for ops dashboards.
 *
 * The token verifier itself has its own dedicated test (`UnsubscribeTokenServiceTest`); here
 * we mock the verifier so each scenario can pin one branch of the controller's response matrix.
 */
class UnsubscribeControllerTest {

    private val tokenService: UnsubscribeTokenService = mock()
    private val unsubscribeService: UnsubscribeService = mock()
    private val meterRegistry = SimpleMeterRegistry()

    private lateinit var controller: UnsubscribeController

    private val userId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val expiresAt: Instant = Instant.parse("2026-06-08T12:00:00Z")

    @BeforeEach
    fun setUp() {
        controller = UnsubscribeController(tokenService, unsubscribeService, meterRegistry)
    }

    // ── GET (renders the confirmation page) ──────────────────────────────────────────────────

    @Test
    fun `GET valid token — 200 with confirmation page mentioning the category`() {
        whenever(tokenService.verify("validtoken")).thenReturn(
            VerifyResult.Valid(userId, SuppressionCategory.REBOOK_REMINDERS, expiresAt),
        )

        val response = controller.renderConfirmation("validtoken")

        assertEquals(HttpStatus.OK, response.statusCode)
        assertTrue(response.body!!.contains(SuppressionCategory.REBOOK_REMINDERS.name), "page must show category")
        assertTrue(response.body!!.contains("type=\"submit\""), "page must include the one-click form")
    }

    @Test
    fun `GET tampered token — 400 with rejection page, no opt-out applied`() {
        whenever(tokenService.verify("bad")).thenReturn(VerifyResult.Tampered)

        val response = controller.renderConfirmation("bad")

        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
    }

    @Test
    fun `GET expired token — 400 with localised expiry copy`() {
        whenever(tokenService.verify("old")).thenReturn(VerifyResult.Expired)
        val response = controller.renderConfirmation("old")
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        assertTrue(response.body!!.contains("истекла"), "expiry rejection must localise reason")
    }

    // ── POST (the actual one-click apply, RFC 8058 endpoint) ─────────────────────────────────

    @Test
    fun `POST valid token first time — 200, opt-out applied with correct user+category+source`() {
        whenever(tokenService.verify("validtoken")).thenReturn(
            VerifyResult.Valid(userId, SuppressionCategory.REBOOK_REMINDERS, expiresAt),
        )
        whenever(unsubscribeService.applyOptOut(userId, SuppressionCategory.REBOOK_REMINDERS, "mailbox-one-click"))
            .thenReturn(true)

        val response = controller.handlePost("validtoken", "mailbox-one-click")

        assertEquals(HttpStatus.OK, response.statusCode)
        verify(unsubscribeService).applyOptOut(eq(userId), eq(SuppressionCategory.REBOOK_REMINDERS), eq("mailbox-one-click"))
        // Metric: applied (vs already_applied) — ops uses this to monitor unsubscribe-rate trends.
        assertEquals(
            1.0,
            meterRegistry.find("notification.email.unsubscribe")
                .tag("outcome", "applied")
                .tag("source", "mailbox-one-click")
                .tag("category", "REBOOK_REMINDERS")
                .counter()?.count() ?: 0.0,
        )
    }

    @Test
    fun `POST already-applied token — still 200 (idempotent), distinct metric tag`() {
        // RFC 8058: re-POSTing the same token must not error. The service signals
        // "already opted out" via the false return value; the wire response is identical.
        whenever(tokenService.verify("validtoken")).thenReturn(
            VerifyResult.Valid(userId, SuppressionCategory.REBOOK_REMINDERS, expiresAt),
        )
        whenever(unsubscribeService.applyOptOut(any(), any(), any())).thenReturn(false)

        val response = controller.handlePost("validtoken", "mailbox-one-click")

        assertEquals(HttpStatus.OK, response.statusCode, "second POST must be idempotent on the wire")
        assertEquals(
            1.0,
            meterRegistry.find("notification.email.unsubscribe")
                .tag("outcome", "already_applied")
                .counter()?.count() ?: 0.0,
        )
        assertEquals(
            0.0,
            meterRegistry.find("notification.email.unsubscribe")
                .tag("outcome", "applied")
                .counter()?.count() ?: 0.0,
        )
    }

    @Test
    fun `POST tampered token — 400, NO opt-out applied`() {
        // The whole point of the HMAC: an attacker can't forge an unsubscribe for someone else.
        whenever(tokenService.verify("forged")).thenReturn(VerifyResult.Tampered)

        val response = controller.handlePost("forged", "mailbox-one-click")

        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
    }

    @Test
    fun `POST expired token — 400`() {
        whenever(tokenService.verify("old")).thenReturn(VerifyResult.Expired)
        val response = controller.handlePost("old", "mailbox-one-click")
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
    }

    @Test
    fun `POST malformed token — 400`() {
        whenever(tokenService.verify("garbage")).thenReturn(VerifyResult.Malformed)
        val response = controller.handlePost("garbage", "mailbox-one-click")
        assertEquals(HttpStatus.BAD_REQUEST, response.statusCode)
    }

    @Test
    fun `POST source param distinguishes button click from mailbox one-click in metrics`() {
        // The `source=button` tag is what ops uses to tell apart "user opened the page and
        // clicked Unsubscribe" (engagement signal) from "mail client fired RFC 8058 directly"
        // (just-don't-want-this signal).
        whenever(tokenService.verify("validtoken")).thenReturn(
            VerifyResult.Valid(userId, SuppressionCategory.DAILY_SUMMARY, expiresAt),
        )
        whenever(unsubscribeService.applyOptOut(any(), any(), eq("button"))).thenReturn(true)

        val response = controller.handlePost("validtoken", "button")

        assertEquals(HttpStatus.OK, response.statusCode)
        verify(unsubscribeService).applyOptOut(eq(userId), eq(SuppressionCategory.DAILY_SUMMARY), eq("button"))
        assertEquals(
            1.0,
            meterRegistry.find("notification.email.unsubscribe")
                .tag("outcome", "applied")
                .tag("source", "button")
                .counter()?.count() ?: 0.0,
        )
    }
}
