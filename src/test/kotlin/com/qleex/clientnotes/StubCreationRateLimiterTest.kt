package com.qleex.clientnotes

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class StubCreationRateLimiterTest {

    private class MutableClock(var instant: Instant) : Clock() {
        override fun instant() = instant
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private val master = UUID.randomUUID()

    private fun limiter(perMinute: Int, clock: Clock) =
        StubCreationRateLimiter(StubContactProperties(maxNameOnlyStubsPerMinute = perMinute), clock)

    @Test
    fun `allows up to the per-minute limit then rejects within the window`() {
        val rl = limiter(perMinute = 3, clock = Clock.fixed(Instant.parse("2026-06-24T10:00:00Z"), ZoneOffset.UTC))
        assertTrue(rl.tryAcquire(master))
        assertTrue(rl.tryAcquire(master))
        assertTrue(rl.tryAcquire(master))
        assertFalse(rl.tryAcquire(master), "4th in the same minute must be throttled")
    }

    @Test
    fun `window resets after 60s`() {
        val clock = MutableClock(Instant.parse("2026-06-24T10:00:00Z"))
        val rl = limiter(perMinute = 1, clock = clock)
        assertTrue(rl.tryAcquire(master))
        assertFalse(rl.tryAcquire(master))
        clock.instant = clock.instant.plusSeconds(60)
        assertTrue(rl.tryAcquire(master), "a fresh window must allow again")
    }

    @Test
    fun `limits are per-master`() {
        val rl = limiter(perMinute = 1, clock = Clock.fixed(Instant.parse("2026-06-24T10:00:00Z"), ZoneOffset.UTC))
        val other = UUID.randomUUID()
        assertTrue(rl.tryAcquire(master))
        assertFalse(rl.tryAcquire(master))
        assertTrue(rl.tryAcquire(other), "a different master has an independent bucket")
    }
}
