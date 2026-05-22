package com.qleex.common.outbox

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface OutboxHandlerRunRepository : JpaRepository<OutboxHandlerRun, OutboxHandlerRunId> {

    /**
     * Stuck-handler diagnostic — handlers that have failed
     * [DEAD_LETTER_THRESHOLD] times or more without ever succeeding.
     * Used by the runbook + alert query, see
     * `docs/runbooks/outbox-partial-failure.md`.
     *
     * Hits the partial index `idx_outbox_handler_runs_stuck` (V58).
     */
    @Query(
        """
        SELECT r FROM OutboxHandlerRun r
        WHERE r.processedAt IS NULL
          AND r.attempts >= :minAttempts
        ORDER BY r.lastAttemptedAt DESC
        """
    )
    fun findStuck(@Param("minAttempts") minAttempts: Int): List<OutboxHandlerRun>

    fun deleteByIdOutboxEventId(outboxEventId: UUID): Long
}
