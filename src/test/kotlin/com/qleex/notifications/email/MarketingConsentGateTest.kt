package com.qleex.notifications.email

import com.qleex.consent.ConsentService
import com.qleex.consent.dto.ConsentPreferencesDto
import com.qleex.consent.enums.ConsentDecision
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * Behavioural contract for [MarketingConsentGate] (PR-38 §7.4):
 *  - Marketing event types correctly identified (5 entries).
 *  - GRANTED → allow + allowed counter.
 *  - DENIED → block + skipped_denied counter.
 *  - UNDECIDED → block + skipped_undecided counter (38-ФЗ default-no).
 *  - Counter tags carry the eventType for per-category dashboards.
 */
class MarketingConsentGateTest {

    private val consentService: ConsentService = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private val gate = MarketingConsentGate(consentService, meterRegistry)

    private fun preferences(marketing: ConsentDecision) = ConsentPreferencesDto(
        functional = ConsentDecision.GRANTED,
        analytics = ConsentDecision.GRANTED,
        analyticsMode = com.qleex.consent.enums.AnalyticsConsentMode.FULL,
        marketing = marketing,
        consentVersion = 1,
        currentPolicyVersion = 1,
        isOutdated = false,
        updatedAt = java.time.Instant.parse("2026-05-15T12:00:00Z"),
    )

    // ── isMarketing ──────────────────────────────────────────────────────

    @Test
    fun `isMarketing — recognises all 5 marketing event types (plan §7-4)`() {
        // Pin the canonical list — a refactor accidentally dropping one
        // would silently let the corresponding template through without
        // consent.
        assertTrue(gate.isMarketing("REBOOK_REMINDER"))
        assertTrue(gate.isMarketing("DAILY_SUMMARY"))
        assertTrue(gate.isMarketing("BIRTHDAY_GREETING"))
        assertTrue(gate.isMarketing("AFTERCARE_SENT"))
        assertTrue(gate.isMarketing("ABANDONED_BOOKING_RECOVERY"))
    }

    @Test
    fun `isMarketing — transactional types are NOT marketing`() {
        // Booking confirmations, password changes, OTP — essential to the
        // service the user signed up for. NOT under 38-ФЗ advertising.
        assertFalse(gate.isMarketing("BOOKING_CONFIRMED"))
        assertFalse(gate.isMarketing("BOOKING_CANCELLED"))
        assertFalse(gate.isMarketing("PASSWORD_CHANGED"))
        assertFalse(gate.isMarketing("REMINDER_24H"))
        assertFalse(gate.isMarketing("OTP_LOGIN"))
    }

    @Test
    fun `isMarketing — case-insensitive (lowercase event type still matches)`() {
        assertTrue(gate.isMarketing("daily_summary"))
        assertTrue(gate.isMarketing("Aftercare_Sent"))
    }

    // ── mayReceiveMarketing ──────────────────────────────────────────────

    @Test
    fun `mayReceiveMarketing — GRANTED allows + allowed counter increments`() {
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.GRANTED))

        val result = gate.mayReceiveMarketing(userId, "DAILY_SUMMARY")

        assertTrue(result)
        assertEquals(
            1.0,
            meterRegistry.counter(MarketingConsentGate.METRIC_GATE, "result", "allowed", "event", "DAILY_SUMMARY").count(),
        )
    }

    @Test
    fun `mayReceiveMarketing — DENIED blocks + skipped_denied counter increments`() {
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.DENIED))

        val result = gate.mayReceiveMarketing(userId, "ABANDONED_BOOKING_RECOVERY")

        assertFalse(result)
        assertEquals(
            1.0,
            meterRegistry.counter(
                MarketingConsentGate.METRIC_GATE,
                "result", "skipped_denied",
                "event", "ABANDONED_BOOKING_RECOVERY",
            ).count(),
        )
    }

    @Test
    fun `mayReceiveMarketing — UNDECIDED blocks STRICT-tier events per 38-ФЗ default-no`() {
        // 38-ФЗ requires EXPLICIT opt-in for drip / unsolicited outreach.
        // BIRTHDAY_GREETING is STRICT: no immediate user utility, UNDECIDED
        // is "we haven't asked yet, so we don't send."
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.UNDECIDED))

        val result = gate.mayReceiveMarketing(userId, "BIRTHDAY_GREETING")

        assertFalse(result)
        assertEquals(
            1.0,
            meterRegistry.counter(
                MarketingConsentGate.METRIC_GATE,
                "result", "skipped_undecided",
                "event", "BIRTHDAY_GREETING",
            ).count(),
        )
    }

    @Test
    fun `mayReceiveMarketing — UNDECIDED ALLOWS OPERATIONAL-tier events (PR-40 §audit-T5)`() {
        // OPERATIONAL tier: categories with immediate user utility at the
        // moment the email fires. DAILY_SUMMARY = master's morning
        // business digest (they signed up for the platform to run their
        // business); AFTERCARE_SENT = client's post-visit care instructions
        // for an appointment they just had. Under UNDECIDED these fire;
        // only explicit DENIED blocks them.
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.UNDECIDED))

        val daily = gate.mayReceiveMarketing(userId, "DAILY_SUMMARY")
        val aftercare = gate.mayReceiveMarketing(userId, "AFTERCARE_SENT")

        assertTrue(daily)
        assertTrue(aftercare)
        assertEquals(
            1.0,
            meterRegistry.counter(
                MarketingConsentGate.METRIC_GATE,
                "result", "allowed_undecided_operational",
                "event", "DAILY_SUMMARY",
            ).count(),
        )
        assertEquals(
            1.0,
            meterRegistry.counter(
                MarketingConsentGate.METRIC_GATE,
                "result", "allowed_undecided_operational",
                "event", "AFTERCARE_SENT",
            ).count(),
        )
    }

    @Test
    fun `mayReceiveMarketing — DENIED still blocks OPERATIONAL tier`() {
        // OPERATIONAL relaxes the UNDECIDED rule, NOT the DENIED rule. A
        // user who explicitly opted out of marketing still doesn't get
        // DAILY_SUMMARY. The opt-out is the master switch.
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.DENIED))

        val result = gate.mayReceiveMarketing(userId, "DAILY_SUMMARY")

        assertFalse(result)
    }

    @Test
    fun `mayReceiveMarketing — OPERATIONAL_MARKETING_EVENT_TYPES pinned to plan-spec set`() {
        // Pin the operational-tier set so a future PR that promotes a
        // STRICT category (e.g., REBOOK_REMINDER) into OPERATIONAL has to
        // update this test deliberately — the relaxed UNDECIDED-allows
        // posture is a regulatory call, not a refactor afterthought.
        assertEquals(
            setOf(
                com.qleex.common.outbox.DomainEventType.DAILY_SUMMARY,
                com.qleex.common.outbox.DomainEventType.AFTERCARE_SENT,
            ),
            MarketingConsentGate.OPERATIONAL_MARKETING_EVENT_TYPES,
        )
    }

    @Test
    fun `mayReceiveMarketing — counter tag uppercase regardless of input casing`() {
        // Caller may pass either case; the counter normalises so dashboards
        // group by event regardless of the source.
        whenever(consentService.getPreferences(eq(null), eq(userId)))
            .thenReturn(preferences(ConsentDecision.GRANTED))

        gate.mayReceiveMarketing(userId, "daily_summary")

        assertEquals(
            1.0,
            meterRegistry.counter(
                MarketingConsentGate.METRIC_GATE,
                "result", "allowed",
                "event", "DAILY_SUMMARY",
            ).count(),
        )
    }
}
