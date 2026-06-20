package com.qleex.bookings

import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Dedups MASTER booking-move requests by client-generated `moveId`.
 *
 * Why this exists: the deferred-undo flush (page-hide/visibility) can fire the move AND a
 * later normal retry can fire the same move. Without dedup, a stale replay of an earlier
 * A→B move (after the booking has since gone B→C) would re-apply a wrong time. The
 * "already at startsAt" no-op check in the service only handles same-target replays; this
 * is the authoritative guard for the stale-target case.
 *
 * **Commit-only recording (correctness, not optimization):** a `moveId` is recorded ONLY
 * via [markCommitted], called AFTER the move's `saveAndFlush` succeeds. If the move's
 * transaction rolls back (e.g. an overlap clash), nothing is recorded — so a genuine retry
 * with the same `moveId` is NOT mistaken for a replay and is correctly re-attempted. This
 * guard is in-memory and non-transactional, so recording before commit would poison the
 * `moveId` on rollback and silently drop the only valid retry.
 *
 * Scope / limitation (by design): in-memory, single-instance. Prod runs a single VM, so this
 * suffices. A restart drops the set; the realistic retry window is seconds and a re-delivery
 * after restart is correctly re-processed (the underlying move is then a no-op if already
 * applied). If the deployment becomes multi-instance, move this to a shared store (DB/Redis).
 */
@Component
class MoveIdempotencyGuard(private val clock: Clock) {

    private val ttl: Duration = Duration.ofMinutes(10)
    private val maxEntries = 10_000
    private val committed = ConcurrentHashMap<UUID, Instant>()

    /**
     * Has a move with this `moveId` already been committed (within the TTL)?
     * `true` → the caller should echo the current state without re-applying (replay).
     * Lazily evicts an expired entry so it is treated as new on the next attempt.
     */
    fun isCommitted(moveId: UUID): Boolean {
        val at = committed[moveId] ?: return false
        if (Duration.between(at, Instant.now(clock)) > ttl) {
            committed.remove(moveId, at)
            return false
        }
        return true
    }

    /**
     * Record a SUCCESSFULLY-committed move. Call only after the move's saveAndFlush returns
     * (never before — see the commit-only-recording note above). Idempotent: a second
     * recording of the same key simply refreshes the timestamp.
     */
    fun markCommitted(moveId: UUID) {
        val now = Instant.now(clock)
        evictIfNeeded(now)
        committed[moveId] = now
    }

    private fun evictIfNeeded(now: Instant) {
        if (committed.size < maxEntries) return
        committed.entries.removeIf { Duration.between(it.value, now) > ttl }
        // Hard cap on a pathological burst: degrade to "no dedup" rather than grow unbounded.
        if (committed.size >= maxEntries) committed.clear()
    }
}
