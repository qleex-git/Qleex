package com.qleex.notifications.email

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class SuspiciousActivitySignalsTest {

    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()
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
}
