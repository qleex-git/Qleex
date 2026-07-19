package com.qleex.clientnotes.importing.repository

import com.qleex.clientnotes.importing.entity.ImportedVisit
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface ImportedVisitRepository : JpaRepository<ImportedVisit, UUID> {
    fun findAllByImportBatchId(importBatchId: UUID): List<ImportedVisit>
    /** Distinct client ids touched by a batch — the revert candidate set (stubs to maybe delete). */
    fun findAllByImportBatchIdOrderByCreatedAtAsc(importBatchId: UUID): List<ImportedVisit>

    /**
     * Natural keys (client, when, what) already recorded for these clients — one query for the whole
     * file, so a re-import can SKIP the rows it already has instead of doubling a client's history.
     *
     * Deliberately a read + skip rather than a UNIQUE constraint: commit() is a single transaction,
     * so a constraint violation would discard the entire batch instead of one duplicate row.
     *
     * `starts_at` comes back as epoch MILLIS, not as a temporal type: a native query's mapping of
     * `timestamptz` depends on the driver/dialect (Timestamp / OffsetDateTime / LocalDateTime), and
     * guessing wrong would throw inside the loop — which, in this single-transaction commit, loses
     * the whole import. A number has exactly one interpretation.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT client_id,
                   (EXTRACT(EPOCH FROM starts_at) * 1000)::bigint AS starts_at_ms,
                   service_name
            FROM imported_visit
            WHERE master_id = :masterId AND client_id IN (:clientIds)
        """,
    )
    fun findVisitKeys(
        @Param("masterId") masterId: UUID,
        @Param("clientIds") clientIds: Collection<UUID>,
    ): List<Array<Any>>

    /**
     * Remove the synthetic aggregate rows a CLIENTS import left for these clients, because a
     * per-visit import now describes the same history in detail. Keeping both double-counts the
     * client's spend and visit total — `client_visit_unified` just SUMs whatever is there.
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            DELETE FROM imported_visit
            WHERE master_id = :masterId
              AND client_id IN (:clientIds)
              AND service_name LIKE :labelPrefix || '%'
        """,
    )
    fun deleteAggregates(
        @Param("masterId") masterId: UUID,
        @Param("clientIds") clientIds: Collection<UUID>,
        @Param("labelPrefix") labelPrefix: String,
    ): Int
}
