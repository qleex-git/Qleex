package com.qleex.bookings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class MoveIdempotencyGuardTest {

    /** Advanceable clock so the TTL-expiry path is exercisable. */
    private class MutableClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
    }

    private val clock = Clock.fixed(Instant.parse("2026-06-01T10:00:00Z"), ZoneOffset.UTC)
    private val guard = MoveIdempotencyGuard(clock)

    @Test
    fun `isCommitted is false until markCommitted, then true on replay`() {
        val moveId = UUID.randomUUID()
        assertFalse(guard.isCommitted(moveId), "unseen moveId must not be considered committed")
        guard.markCommitted(moveId)
        assertTrue(guard.isCommitted(moveId), "after a committed move, a replay is deduped")
        assertTrue(guard.isCommitted(moveId), "subsequent replays also deduped")
    }

    @Test
    fun `distinct moveIds are independent`() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        guard.markCommitted(a)
        assertTrue(guard.isCommitted(a))
        assertFalse(guard.isCommitted(b))
    }

    @Test
    fun `committed entry expires after the TTL`() {
        val mutableClock = MutableClock(Instant.parse("2026-06-01T10:00:00Z"))
        val ttlGuard = MoveIdempotencyGuard(mutableClock)
        val moveId = UUID.randomUUID()

        ttlGuard.markCommitted(moveId)
        assertTrue(ttlGuard.isCommitted(moveId), "committed within TTL")

        mutableClock.now = mutableClock.now.plus(Duration.ofMinutes(11)) // past the 10-min TTL
        assertFalse(ttlGuard.isCommitted(moveId), "expired past TTL is no longer committed")
    }
}
