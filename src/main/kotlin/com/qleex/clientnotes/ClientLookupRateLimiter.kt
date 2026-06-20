package com.qleex.clientnotes

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-master fixed-window rate limit for the phone dup-lookup. The lookup only ever reveals a
 * master's OWN clients, so the enumeration surface is already small; this caps a misbehaving
 * master from probing many numbers in a burst. In-memory, single-instance (matches MoveIdempotencyGuard).
 */
@Component
class ClientLookupRateLimiter(private val clock: Clock) {

    companion object {
        const val MAX_PER_WINDOW = 30
        const val WINDOW_SECONDS = 60L
    }

    private data class Bucket(val windowStart: Instant, val count: Int)

    private val buckets = ConcurrentHashMap<UUID, Bucket>()

    /** Returns true if the call is allowed (and records it); false when the master is over the limit. */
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
                existing.count >= MAX_PER_WINDOW -> {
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
