package com.qleex.clientnotes

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * T1.1 anti-abuse — per-master fixed-window throttle on INTERACTIVE name-only STUB creation (the
 * walk-in path). The count cap (StubContactProperties.maxActiveStubsPerMaster) bounds the TOTAL; this
 * bounds the RATE so a misbehaving master can't spray name-only stubs in a burst. In-memory,
 * single-instance (mirrors [ClientLookupRateLimiter] / MoveIdempotencyGuard). Bulk import is exempt —
 * it is not routed through this limiter (see StubClientFactory).
 */
@Component
class StubCreationRateLimiter(
    private val properties: StubContactProperties,
    private val clock: Clock,
) {
    companion object {
        const val WINDOW_SECONDS = 60L
    }

    private data class Bucket(val windowStart: Instant, val count: Int)

    private val buckets = ConcurrentHashMap<UUID, Bucket>()

    /** True if allowed (and records it); false when the master is over maxNameOnlyStubsPerMinute. */
    fun tryAcquire(masterId: UUID): Boolean {
        val now = Instant.now(clock)
        var allowed = false
        // The remapping function runs atomically under the per-key bin lock, so the captured
        // `allowed` flag is set without a race.
        buckets.compute(masterId) { _, existing ->
            when {
                existing == null || now.epochSecond - existing.windowStart.epochSecond >= WINDOW_SECONDS -> {
                    allowed = true
                    Bucket(now, 1)
                }
                existing.count >= properties.maxNameOnlyStubsPerMinute -> {
                    allowed = false
                    existing
                }
                else -> {
                    allowed = true
                    existing.copy(count = existing.count + 1)
                }
            }
        }
        return allowed
    }
}
