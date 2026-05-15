package com.qleex.notifications.email

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Behavioural contract for [EmailIpBlockSignupThrottle] (PR-34 §9.3 row 4):
 *  - Below threshold → silent allow.
 *  - At threshold → throw EMAIL_IP_BLOCK_THROTTLED + counter.
 *  - IPv4 grouped at /24, IPv6 at /48.
 *  - Plus-addressing canonicalised so a+1@x and a+2@x count as one.
 *  - Redis exception → fail-OPEN (upstream rate-limit caps damage).
 *  - Null / malformed IP → silent no-op (upstream filter rejected earlier
 *    or there's no signal to score).
 */
class EmailIpBlockSignupThrottleTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val zsetOps: ZSetOperations<String, String> = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-15T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val throttle = EmailIpBlockSignupThrottle(
        redisTemplate = redisTemplate,
        meterRegistry = meterRegistry,
        clock = clock,
        environment = "test",
    )

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForZSet()).thenReturn(zsetOps)
        whenever(zsetOps.removeRangeByScore(any(), any(), any())).thenReturn(0L)
        whenever(zsetOps.add(any(), any(), any())).thenReturn(true)
        whenever(redisTemplate.expire(any(), any())).thenReturn(true)
    }

    @Test
    fun `below threshold — allows silently, ok counter increments`() {
        whenever(zsetOps.zCard(any())).thenReturn(5L)

        throttle.recordAndCheck("203.0.113.50", "first@example.com")

        assertEquals(
            1.0,
            meterRegistry.counter(EmailIpBlockSignupThrottle.METRIC_CHECKED, "result", "ok").count(),
        )
        val throttledTotal = meterRegistry.find(EmailIpBlockSignupThrottle.METRIC_THROTTLED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, throttledTotal)
    }

    @Test
    fun `at threshold — throws EMAIL_IP_BLOCK_THROTTLED with ipv4 family tag`() {
        whenever(zsetOps.zCard(any())).thenReturn(EmailIpBlockSignupThrottle.SIGNUPS_PER_IP_BLOCK_PER_HOUR)

        val ex = assertThrows(BusinessRuleException::class.java) {
            throttle.recordAndCheck("203.0.113.50", "attacker20@example.com")
        }
        assertEquals(ErrorCode.EMAIL_IP_BLOCK_THROTTLED, ex.errorCode)
        assertEquals(
            1.0,
            meterRegistry.counter(EmailIpBlockSignupThrottle.METRIC_THROTTLED, "family", "ipv4").count(),
        )
    }

    @Test
    fun `IPv4 grouped at slash 24 — same prefix shares key`() {
        // 203.0.113.50 and 203.0.113.200 both fall in 203.0.113.0/24 → same key.
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("203.0.113.50", "a@example.com")
        throttle.recordAndCheck("203.0.113.200", "b@example.com")

        argumentCaptor<String>().apply {
            verify(zsetOps, org.mockito.kotlin.times(2)).add(capture(), any(), any())
            assertEquals("test:throttle:email:ipblock:203.0.113", firstValue)
            assertEquals("test:throttle:email:ipblock:203.0.113", secondValue)
        }
    }

    @Test
    fun `IPv6 grouped at slash 48 — first 3 hextets`() {
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("2001:db8:cafe:beef::1", "a@example.com")

        argumentCaptor<String>().apply {
            verify(zsetOps).add(capture(), any(), any())
            assertEquals("test:throttle:email:ipblock:2001:db8:cafe", firstValue)
        }
    }

    @Test
    fun `IPv6 zero-run normalised — leading double-colon expands left-aligned`() {
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("2001::1", "a@example.com")

        argumentCaptor<String>().apply {
            verify(zsetOps).add(capture(), any(), any())
            assertEquals("test:throttle:email:ipblock:2001:0:0", firstValue)
        }
    }

    @Test
    fun `IPv6 at threshold — throws with ipv6 family tag`() {
        whenever(zsetOps.zCard(any())).thenReturn(EmailIpBlockSignupThrottle.SIGNUPS_PER_IP_BLOCK_PER_HOUR)

        val ex = assertThrows(BusinessRuleException::class.java) {
            throttle.recordAndCheck("2001:db8:cafe:beef::20", "attacker@example.com")
        }
        assertEquals(ErrorCode.EMAIL_IP_BLOCK_THROTTLED, ex.errorCode)
        assertEquals(
            1.0,
            meterRegistry.counter(EmailIpBlockSignupThrottle.METRIC_THROTTLED, "family", "ipv6").count(),
        )
    }

    @Test
    fun `Redis key is namespaced per environment`() {
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("198.51.100.7", "a@example.com")

        argumentCaptor<String>().apply {
            verify(zsetOps).add(capture(), any(), any())
            assertEquals("test:throttle:email:ipblock:198.51.100", firstValue)
        }
    }

    @Test
    fun `plus-addressing canonicalised — a+1@x and a+2@x hash to the same member`() {
        // Mirror EmailAbuseDetector's plus-stripping so cross-detector counts agree.
        whenever(zsetOps.zCard(any())).thenReturn(0L)

        throttle.recordAndCheck("203.0.113.50", "alice+work@example.com")
        throttle.recordAndCheck("203.0.113.50", "alice+home@example.com")

        argumentCaptor<String>().apply {
            verify(zsetOps, org.mockito.kotlin.times(2)).add(any(), capture(), any())
            assertEquals(firstValue, secondValue)
        }
    }

    @Test
    fun `Redis exception — fails OPEN and increments error counter`() {
        whenever(zsetOps.removeRangeByScore(any(), any(), any()))
            .thenThrow(RuntimeException("redis blip"))

        // No throw — caller proceeds despite the Redis failure.
        throttle.recordAndCheck("203.0.113.50", "a@example.com")

        assertEquals(1.0, meterRegistry.counter(EmailIpBlockSignupThrottle.METRIC_ERRORS).count())
    }

    @Test
    fun `null client IP — silent no-op, Redis never touched`() {
        throttle.recordAndCheck(null, "a@example.com")

        verify(redisTemplate, never()).opsForZSet()
        // No counters fire either — the no-IP case is upstream's signal,
        // not ours to flag.
        val checkedTotal = meterRegistry.find(EmailIpBlockSignupThrottle.METRIC_CHECKED)
            .counters().sumOf { it.count() }
        assertEquals(0.0, checkedTotal)
    }

    @Test
    fun `malformed IP — silent no-op`() {
        throttle.recordAndCheck("not-an-ip", "a@example.com")
        throttle.recordAndCheck("999.999.999.999", "b@example.com")
        throttle.recordAndCheck("1.2.3", "c@example.com")
        throttle.recordAndCheck("", "d@example.com")

        verify(redisTemplate, never()).opsForZSet()
    }

    @Test
    fun `extractIpBlock unit — IPv4 strips last octet`() {
        assertEquals("192.168.0", throttle.extractIpBlock("192.168.0.123"))
    }

    @Test
    fun `extractIpBlock unit — IPv6 strips to first 3 hextets, lowercase`() {
        assertEquals("2001:db8:cafe", throttle.extractIpBlock("2001:DB8:CAFE:beef::1"))
    }

    @Test
    fun `extractIpBlock unit — null and malformed return null`() {
        assertNull(throttle.extractIpBlock(null))
        assertNull(throttle.extractIpBlock(""))
        assertNull(throttle.extractIpBlock("not.an.ip"))
        assertNull(throttle.extractIpBlock("256.1.1.1"))
    }
}
