package com.qleex.clientnotes.importing.repository

import com.qleex.clientnotes.importing.entity.ImportedVisit
import org.springframework.data.jpa.repository.JpaRepository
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
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT client_id, starts_at, service_name
            FROM imported_visit
            WHERE master_id = :masterId AND client_id IN (:clientIds)
        """,
    )
    fun findVisitKeys(
        @Param("masterId") masterId: UUID,
        @Param("clientIds") clientIds: Collection<UUID>,
    ): List<Array<Any>>
}
