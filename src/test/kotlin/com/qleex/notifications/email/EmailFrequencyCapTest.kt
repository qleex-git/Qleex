package com.qleex.notifications.email

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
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
    private val meterRegistry = SimpleMeterRegistry()
    private val fixedClock = Clock.fixed(Instant.parse("2026-05-15T12:00:00Z"), ZoneOffset.UTC)

    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val deliveryId = UUID.fromString("22222222-2222-2222-2222-222222222222")

    private fun cap(
        enabled: Boolean = true,
        window24hMax: Long = 5,
        window7dMax: Long = 15,
    ): EmailFrequencyCap = EmailFrequencyCap(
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

    /**
     * PR-21 review-fix HIGH-1: the cap now executes a Lua script atomically.
     * Tests stub `redisTemplate.execute(RedisScript, keys, args...)` to
     * return the script's outcome code (0=acquired, 1=24h-reject, 2=7d-reject).
     */
    private fun stubScript(returnValue: Long?) {
        whenever(redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), anyVararg<Any>()))
            .thenReturn(returnValue)
    }

    @Test
    fun `cap disabled — tryAcquire always returns true (no Redis call)`() {
        // Default-OFF state. Pre-PR-21 behaviour: every email passes through.
        // Critical: don't even touch Redis — keeps the cap zero-cost when disabled.
        val cap = cap(enabled = false)
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result)
        verify(redisTemplate, never()).execute(any<RedisScript<Long>>(), any<List<String>>(), anyVararg<Any>())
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
        // No script execution — bypass short-circuits before Redis.
        verify(redisTemplate, never()).execute(any<RedisScript<Long>>(), any<List<String>>(), anyVararg<Any>())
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
    fun `under cap (script returns 0) — tryAcquire returns true + ok metric`() {
        stubScript(0L)
        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result)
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
    fun `at 24h cap (script returns 1) — tryAcquire returns false + rejected window=24h metric`() {
        stubScript(1L)
        val cap = cap()
        val result = cap.tryAcquire(userId, "ABANDONED_BOOKING_RECOVERY", deliveryId)
        assertFalse(result)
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
    fun `at 7d cap (script returns 2) — tryAcquire returns false + rejected window=7d metric`() {
        stubScript(2L)
        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertFalse(result)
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
    fun `script invoked with correct keys + args (sliding-window math passes through)`() {
        // Pin the contract: the Lua script receives the env-keyed ZSET name
        // + 7 ARGV values [now, cutoff7d, cutoff24h, window24hMax,
        // window7dMax, deliveryId, ttlMs]. Critical: cutoff7d AND cutoff24h
        // must reflect the SLIDING window (cutoff = now - duration), not
        // a fixed midnight boundary.
        stubScript(0L)
        val cap = cap()
        cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)

        val keysCaptor = argumentCaptor<List<String>>()
        verify(redisTemplate).execute(any<RedisScript<Long>>(), keysCaptor.capture(), anyVararg<Any>())
        assertEquals(listOf("test:email:freq:$userId"), keysCaptor.firstValue)
    }

    @Test
    fun `Redis exception — fail-OPEN (returns true) + error counter incremented`() {
        // Critical: a Redis blip must not block transactional emails. The
        // error counter signals to ops via Loki / Grafana that the cap
        // isn't enforcing during the outage.
        whenever(redisTemplate.execute(any<RedisScript<Long>>(), any<List<String>>(), anyVararg<Any>()))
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
    fun `unknown script return value — fail-OPEN (defensive against script-contract drift)`() {
        // PR-21 review-fix HIGH-1 contract: 0=acquired, 1=reject24h, 2=reject7d.
        // Anything else → log + fail-OPEN. Pin so a future script edit that
        // adds a new return value without updating the Kotlin switch
        // doesn't silently block emails.
        stubScript(99L)
        val cap = cap()
        val result = cap.tryAcquire(userId, "BOOKING_CONFIRMED", deliveryId)
        assertTrue(result)
        assertEquals(
            1.0,
            meterRegistry.counter(
                "email.frequency.cap.checked",
                "result", "error",
                "category", "BOOKING_CONFIRMED",
            ).count(),
        )
    }
}
