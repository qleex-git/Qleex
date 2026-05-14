package com.qleex.notifications.email

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * PR-21 — pins the sliding-window per-user email frequency cap contract.
 *
 * Critical invariants:
 *  - Disabled flag (default) → all sends pass through (legacy behaviour)
 *  - SECURITY-class events bypass the cap regardless of state
 *  - At/over the 24h cap → reject + metric, no ZSET write
 *  - At/over the 7d cap → reject + metric, no ZSET write
 *  - Sliding window: trim before count (RFC: "in the last N hours/days",
 *    not "since some boundary")
 *  - Redis failure → fail-OPEN (return true) — don't block emails on a blip
 */
class EmailFrequencyCapTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val zsetOps: ZSetOperations<String, String> = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val fixedClock = Clock.fixed(Instant.parse("2026-05-15T12:00:00Z"), ZoneOffset.UTC)

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val deliveryId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    private fun cap(
        enabled: Boolean = true,
        window24hMax: Long = 5,
        window7dMax: Long = 15,
    ): EmailFrequencyCap {
        whenever(redisTemplate.opsForZSet()).thenReturn(zsetOps)
        return EmailFrequencyCap(
            redisTemplate = redisTemplate,
            meterRegistry = meterRegistry,
            clock = fixedClock,
            properties = EmailFrequencyCapProperties(
                enabled = enabled,
                window24hMax = window24hMax,
                window7dMax = window7dMax,
            ),
            environment = "test",
        )
    }

    @Test
    fun `cap disabled — tryAcquire always returns true (no Redis call)`() {
        // Default-OFF state. Pre-PR-21 behaviour: every email passes through.
        // Critical: don't even touch Redis — keeps the cap zero-cost when disabled.
        val cap = cap(enabled = false)
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result)
        verify(redisTemplate, org.mockito.kotlin.never()).opsForZSet()
    }

    @Test
    fun `SECURITY event bypasses cap — tryAcquire returns true without Redis check`() {
        // Integrity-critical mails (OTP, magic-link, password-changed,
        // new-device-login, etc.) MUST be delivered regardless of the cap.
        // Issue-point rate limiters (OtpCodeService, RateLimitFilter)
        // already throttle the security-mail rates at their own layer.
        val cap = cap(enabled = true)
        val result = cap.tryAcquire(userId, "OTP", deliveryId)
        assertTrue(result)
        // Bypass metric incremented with the right tags.
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "bypass_security",
                "category", "OTP",
            ).count(),
        )
        // No ZSET interaction — bypass short-circuits before Redis.
        verify(zsetOps, org.mockito.kotlin.never()).count(any(), any(), any())
    }

    @Test
    fun `SECURITY bypass — case-insensitive match (lowercase eventType normalised)`() {
        // Caller might pass eventType in lowercase from a legacy code path.
        // Cap normalises to uppercase before checking SECURITY_EVENT_TYPES.
        val cap = cap(enabled = true)
        assertTrue(cap.tryAcquire(userId, "otp", deliveryId))
        assertTrue(cap.tryAcquire(userId, "Magic_Link", deliveryId))
        assertTrue(cap.tryAcquire(userId, "new_device_login", deliveryId))
    }

    @Test
    fun `under cap — tryAcquire returns true, ZADDs the new send`() {
        // 3 sends in the last 24h, cap is 5. Should pass.
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.count(any(), any(), any())).thenReturn(3L) // 24h count
        whenever(zsetOps.zCard(any())).thenReturn(8L) // 7d total (under 15 cap)

        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result)
        // ZADD invoked with the new deliveryId.
        verify(zsetOps).add(eq("test:email:freq:$userId"), eq(deliveryId.toString()), any())
        // Success counter.
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "ok",
                "category", "BOOKING_CONFIRMED",
            ).count(),
        )
    }

    @Test
    fun `at 24h cap — tryAcquire returns false, no ZADD, rejected metric emitted`() {
        // 5 sends in the last 24h, cap is 5. Should reject (>=).
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.count(any(), any(), any())).thenReturn(5L)
        // zCard not consulted — 24h check rejects first.

        val cap = cap()
        val result = cap.tryAcquire(userId, "ABANDONED_BOOKING_RECOVERY", deliveryId)
        assertFalse(result)
        verify(zsetOps, org.mockito.kotlin.never()).add(any(), any(), any())
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.rejected",
                "category", "ABANDONED_BOOKING_RECOVERY",
                "window", "24h",
            ).count(),
        )
    }

    @Test
    fun `at 7d cap (under 24h cap) — tryAcquire returns false with window=7d label`() {
        // 2 sends in the last 24h (under 5 cap) but 15 in the last 7d (at cap).
        // 7d limit catches this case.
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.count(any(), any(), any())).thenReturn(2L) // 24h
        whenever(zsetOps.zCard(any())).thenReturn(15L) // 7d at cap

        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertFalse(result)
        verify(zsetOps, org.mockito.kotlin.never()).add(any(), any(), any())
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.rejected",
                "category", "BOOKING_CONFIRMED",
                "window", "7d",
            ).count(),
        )
    }

    @Test
    fun `sliding window — old entries trimmed via removeRangeByScore BEFORE count`() {
        // Pin the order: trim must run before count, otherwise counts include
        // stale entries from > 7d ago. removeRangeByScore is called with score
        // range (0.0, now-7d-ms).
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(2L)
        whenever(zsetOps.count(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        val cap = cap()
        cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)

        val nowMs = fixedClock.instant().toEpochMilli()
        val cutoff7dMs = nowMs - java.time.Duration.ofDays(7).toMillis()
        verify(zsetOps).removeRangeByScore(
            eq("test:email:freq:$userId"),
            eq(0.0),
            eq(cutoff7dMs.toDouble()),
        )
    }

    @Test
    fun `Redis failure — fail-OPEN (returns true) + error counter incremented`() {
        // Critical: a Redis blip must not block transactional emails. The
        // error counter signals to ops via Loki / Grafana that the cap
        // isn't enforcing during the outage.
        whenever(zsetOps.removeRangeByScore(any(), any(), any()))
            .thenThrow(RuntimeException("redis blip"))

        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result, "Redis failure must fail-OPEN — emails flow during Redis outage")
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "error",
                "category", "BOOKING_CONFIRMED",
            ).count(),
        )
    }

    @Test
    fun `cap with custom limits (1, 2) — second non-security email rejected on 24h window`() {
        // Edge case: super-tight cap. Verifies the limit reads from properties,
        // not from the constants.
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.count(any(), any(), any())).thenReturn(1L) // at 24h cap of 1

        val cap = cap(window24hMax = 1, window7dMax = 2)
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertFalse(result, "Custom 24h cap of 1 should reject the 2nd send")
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.rejected",
                "category", "BOOKING_CONFIRMED",
                "window", "24h",
            ).count(),
        )
    }
}
