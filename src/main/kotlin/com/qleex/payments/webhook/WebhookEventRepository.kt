package com.qleex.payments.webhook

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface WebhookEventRepository : JpaRepository<WebhookEvent, UUID> {

    @Query("""
        SELECT e FROM WebhookEvent e
        WHERE e.processedAt IS NULL
          AND (e.nextRetryAt IS NULL OR e.nextRetryAt <= :now)
        ORDER BY e.receivedAt
        LIMIT 50
    """)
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
