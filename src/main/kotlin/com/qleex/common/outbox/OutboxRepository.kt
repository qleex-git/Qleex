package com.qleex.common.outbox

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface OutboxRepository : JpaRepository<OutboxEvent, UUID> {

    /**
     * F82: bulk-delete successfully-processed outbox rows older than [cutoff].
     * Outbox payloads carry PII (BookingNotificationData has client names,
     * timestamps, master details) so unbounded retention is a 152-ФЗ
     * exposure point even though each row was processed long ago.
     * Dead-lettered rows stay (forensic forever — see [OutboxEvent]).
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM OutboxEvent e WHERE e.processedAt IS NOT NULL AND e.processedAt < :cutoff")
    fun deleteProcessedOlderThan(@Param("cutoff") cutoff: Instant): Int

    /**
     * SUPERSEDED for production by [findClaimableForUpdate] (H1 two-phase claim); retained
     * only as a read helper for tests/diagnostics that want the raw unprocessed set with no
     * `claimed_at` visibility filter. Do NOT reintroduce it into the processing loop — it has
     * no claim marker, so it would re-select in-flight events.
     *
     * Fetch up to 100 unprocessed events with `FOR UPDATE SKIP LOCKED` —
     * concurrent OutboxProcessingService runs (multiple pods) get
     * disjoint batches without blocking each other.
     *
     * Without SKIP LOCKED two pods racing on the same SELECT both
     * read the same rows; both process; both write `processed_at`;
     * downstream handlers fire twice (e.g. two notification deliveries,
     * two T-Bank webhook dispatches). SKIP LOCKED makes each pod claim
     * its own slice — pod-A locks rows 1-100, pod-B sees those locked
     * and gets the next 100.
     *
     * Native query because Spring Data JPA's derived-name DSL doesn't
     * expose lock hints; even @Lock(PESSIMISTIC_WRITE) does not emit
     * `SKIP LOCKED`.
     *
     * Caller transaction must stay open until each event is processed;
     * locks are tx-scoped and release at COMMIT.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT *
              FROM outbox_events
             WHERE processed_at IS NULL
               AND dead_lettered_at IS NULL
             ORDER BY created_at ASC
             LIMIT 100
             FOR UPDATE SKIP LOCKED
        """,
    )
    fun findUnprocessedForUpdate(): List<OutboxEvent>

    /**
     * V70 two-phase claim (H1) — select the next batch of *claimable* events with
     * `FOR UPDATE SKIP LOCKED`, to be stamped `claimed_at` and COMMITted by a short
     * CLAIM transaction. The extra `claimed_at` predicate excludes rows another
     * processor (or this pod's own prior tick) is still working through, so an
     * in-flight event isn't double-dispatched — while a *stale* claim (older than
     * [staleBefore], i.e. a crashed processor) is picked back up, preserving
     * at-least-once delivery.
     *
     * Unlike [findUnprocessedForUpdate] this transaction is short: the caller
     * stamps `claimed_at`, COMMITs (releasing the row locks), and only THEN runs the
     * handlers — each in its own per-event transaction — so no DB connection or row
     * lock is held across the handlers' network I/O.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT *
              FROM outbox_events
             WHERE processed_at IS NULL
               AND dead_lettered_at IS NULL
               AND (claimed_at IS NULL OR claimed_at < :staleBefore)
             ORDER BY created_at ASC
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
        """,
    )
    fun findClaimableForUpdate(
        @Param("staleBefore") staleBefore: Instant,
        @Param("limit") limit: Int,
    ): List<OutboxEvent>

    /**
     * Same as [findClaimableForUpdate] but skips [excludeIds] — the events this tick has
     * ALREADY attempted. A handled failure clears the event's `claimed_at` (so the NEXT tick
     * retries it immediately, ~5s, rather than waiting out the visibility window), but that
     * would also make it claimable again within the CURRENT tick and spin the claim-one-at-a-time
     * loop; excluding the already-attempted ids stops that while still letting the loop advance to
     * fresh events. [excludeIds] MUST be non-empty (an empty `NOT IN ()` is invalid SQL — the
     * caller uses [findClaimableForUpdate] when nothing has been attempted yet).
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT *
              FROM outbox_events
             WHERE processed_at IS NULL
               AND dead_lettered_at IS NULL
               AND (claimed_at IS NULL OR claimed_at < :staleBefore)
               AND id NOT IN (:excludeIds)
             ORDER BY created_at ASC
             LIMIT :limit
             FOR UPDATE SKIP LOCKED
        """,
    )
    fun findClaimableForUpdateExcluding(
        @Param("staleBefore") staleBefore: Instant,
        @Param("excludeIds") excludeIds: Collection<UUID>,
        @Param("limit") limit: Int,
    ): List<OutboxEvent>
}
