package com.qleex.payments.webhook

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface WebhookEventRepository : JpaRepository<WebhookEvent, UUID> {

    /**
     * `FOR UPDATE SKIP LOCKED` — concurrent WebhookProcessor runs
     * across multiple pods get disjoint batches. Without it, two pods
     * read the same 50 events, both dispatch downstream, and we
     * double-emit (two T-Bank confirmations, two booking-status
     * notifications, etc.). Native query because JPQL doesn't expose
     * `SKIP LOCKED` (even @Lock(PESSIMISTIC_WRITE) doesn't emit it).
     * Caller's @Transactional must wrap processing so the row locks
     * survive until COMMIT.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT *
              FROM webhook_events
             WHERE processed_at IS NULL
               AND (next_retry_at IS NULL OR next_retry_at <= :now)
             ORDER BY received_at ASC
             LIMIT 50
             FOR UPDATE SKIP LOCKED
        """,
    )
    fun findReadyForProcessing(now: Instant): List<WebhookEvent>

    /**
     * Deletes successfully processed events (no error) older than [cutoff].
     * Returns the number of deleted rows.
     */
    @Modifying
    @Query("DELETE FROM WebhookEvent e WHERE e.processedAt IS NOT NULL AND e.processedAt < :cutoff AND e.error IS NULL")
    fun deleteSuccessfulProcessedBefore(@Param("cutoff") cutoff: Instant): Int

    /**
     * Deletes dead-letter events (has error, processedAt set) older than [cutoff].
     * Returns the number of deleted rows.
     */
    @Modifying
    @Query("DELETE FROM WebhookEvent e WHERE e.processedAt IS NOT NULL AND e.processedAt < :cutoff AND e.error IS NOT NULL")
    fun deleteFailedProcessedBefore(@Param("cutoff") cutoff: Instant): Int
}
