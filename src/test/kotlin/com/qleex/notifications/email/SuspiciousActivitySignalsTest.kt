package com.qleex.notifications.email

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import org.springframework.data.redis.core.ZSetOperations
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class SuspiciousActivitySignalsTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()
    private val zsetOps: ZSetOperations<String, String> = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val now: Instant = Instant.parse("2026-05-15T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)
    private val userId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private val signals = SuspiciousActivitySignals(
        redisTemplate = redisTemplate,
        meterRegistry = meterRegistry,
        clock = clock,
        environment = "test",
    )

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(redisTemplate.opsForZSet()).thenReturn(zsetOps)
    }

    @Test
    fun `markNewDeviceLogin writes namespaced key with current epoch-ms and 1h TTL`() {
        signals.markNewDeviceLogin(userId)

        val keyCap = argumentCaptor<String>()
        val valCap = argumentCaptor<String>()
        val ttlCap = argumentCaptor<Duration>()
        verify(valueOps).set(keyCap.capture(), valCap.capture(), ttlCap.capture())

        assertEquals("test:suspicious:last_device_change:$userId", keyCap.firstValue)
        assertEquals(now.toEpochMilli().toString(), valCap.firstValue)
        assertEquals(Duration.ofHours(1), ttlCap.firstValue)
    }

    @Test
    fun `lastNewDeviceLoginAt returns the Instant when marker present`() {
        val markerMs = now.minusSeconds(60).toEpochMilli()
        whenever(valueOps.get("test:suspicious:last_device_change:$userId")).thenReturn(markerMs.toString())

        val result = signals.lastNewDeviceLoginAt(userId)

        assertEquals(Instant.ofEpochMilli(markerMs), result)
    }

    @Test
    fun `lastNewDeviceLoginAt returns null when marker absent`() {
        whenever(valueOps.get(any())).thenReturn(null)

        assertNull(signals.lastNewDeviceLoginAt(userId))
    }

    @Test
    fun `markNewDeviceLogin fails OPEN on Redis exception — error counter increments`() {
        whenever(valueOps.set(any<String>(), any(), any<Duration>()))
            .thenThrow(RuntimeException("redis blip"))

        // No throw — caller continues even if the marker write fails.
        signals.markNewDeviceLogin(userId)

        assertEquals(
            1.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "mark_new_device").count(),
        )
    }

    @Test
    fun `lastNewDeviceLoginAt fails OPEN on Redis exception — returns null + error counter`() {
        whenever(valueOps.get(any())).thenThrow(RuntimeException("redis blip"))

        val result = signals.lastNewDeviceLoginAt(userId)

        assertNull(result)
        assertEquals(
            1.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "read_new_device").count(),
        )
    }

    @Test
    fun `lastNewDeviceLoginAt fails OPEN on malformed value — returns null + DISTINCT counter tag`() {
        // Manually-corrupted Redis value (Long.parseLong throws on
        // non-numeric content). The signal silently fails rather than
        // poisoning the detector. PR-36 review MED-1: the malformed-value
        // path emits a separate `op=malformed_new_device` tag so ops
        // doesn't confuse data corruption with Redis-down.
        whenever(valueOps.get(any())).thenReturn("not-a-number")

        val result = signals.lastNewDeviceLoginAt(userId)

        assertNull(result)
        assertEquals(
            1.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "malformed_new_device").count(),
        )
        // The Redis-I/O tag must NOT have fired for this path.
        assertEquals(
            0.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "read_new_device").count(),
        )
    }

    // ── PR-37 §9.5 — sign-in geo cluster ─────────────────────────────────

    @Test
    fun `recordSignInGeo writes ZADD with current time-score and 30d TTL when cluster has room`() {
        whenever(zsetOps.zCard(any())).thenReturn(3L) // 3 of 7 entries — no trim needed

        signals.recordSignInGeo(userId, 524901L) // Moscow geoname-id

        val keyCap = argumentCaptor<String>()
        val memberCap = argumentCaptor<String>()
        val scoreCap = argumentCaptor<Double>()
        verify(zsetOps).add(keyCap.capture(), memberCap.capture(), scoreCap.capture())
        assertEquals("test:suspicious:signin_geo:$userId", keyCap.firstValue)
        assertEquals("524901", memberCap.firstValue)
        assertEquals(now.toEpochMilli().toDouble(), scoreCap.firstValue)

        // 30-day TTL refreshed on every write — active users never lose their cluster.
        val ttlCap = argumentCaptor<Duration>()
        verify(redisTemplate).expire(eq("test:suspicious:signin_geo:$userId"), ttlCap.capture())
        assertEquals(Duration.ofDays(30), ttlCap.firstValue)

        // Below the cluster cap — removeRange must NOT have been called.
        verify(zsetOps, org.mockito.kotlin.never()).removeRange(any(), any(), any())
    }

    @Test
    fun `recordSignInGeo trims oldest when cluster exceeds 7 entries`() {
        // 8 entries → trim the single oldest (rank 0..0).
        whenever(zsetOps.zCard(any())).thenReturn(8L)

        signals.recordSignInGeo(userId, 524901L)

        val startCap = argumentCaptor<Long>()
        val endCap = argumentCaptor<Long>()
        verify(zsetOps).removeRange(eq("test:suspicious:signin_geo:$userId"), startCap.capture(), endCap.capture())
        assertEquals(0L, startCap.firstValue)
        // size - SIGNIN_GEO_CLUSTER_SIZE - 1 == 8 - 7 - 1 == 0 → trim rank 0..0 (one entry).
        assertEquals(0L, endCap.firstValue)
    }

    @Test
    fun `recentSignInGeos parses geoname-ids and skips malformed entries`() {
        whenever(zsetOps.range(any(), any(), any())).thenReturn(setOf("524901", "498817", "not-a-number"))

        val geos = signals.recentSignInGeos(userId)

        // Malformed entry silently dropped — not the detector's job to alarm
        // on a single corrupted member.
        assertEquals(setOf(524901L, 498817L), geos)
    }

    @Test
    fun `recentSignInGeos returns empty set when no entries`() {
        whenever(zsetOps.range(any(), any(), any())).thenReturn(emptySet())

        assertEquals(emptySet<Long>(), signals.recentSignInGeos(userId))
    }

    @Test
    fun `recentSignInGeos returns empty set when Redis returns null`() {
        whenever(zsetOps.range(any(), any(), any())).thenReturn(null)

        assertEquals(emptySet<Long>(), signals.recentSignInGeos(userId))
    }

    @Test
    fun `recordSignInGeo fails OPEN on Redis exception — error counter increments`() {
        whenever(zsetOps.add(any<String>(), any<String>(), any<Double>()))
            .thenThrow(RuntimeException("redis blip"))

        signals.recordSignInGeo(userId, 524901L)

        assertEquals(
            1.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "record_geo").count(),
        )
    }

    @Test
    fun `recentSignInGeos fails OPEN on Redis exception — returns empty + error counter`() {
        whenever(zsetOps.range(any(), any(), any())).thenThrow(RuntimeException("redis blip"))

        val result = signals.recentSignInGeos(userId)

        assertEquals(emptySet<Long>(), result)
        assertEquals(
            1.0,
            meterRegistry.counter(SuspiciousActivitySignals.METRIC_ERRORS, "op", "read_geo").count(),
        )
    }
}
