package com.qleex.clientnotes

import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.util.UUID

/**
 * Phase 4 — the master's WHOLE visit history, for the "take your data and go" export.
 *
 * Mirrors the `client_visit_unified` view (completed bookings ∪ imported visits) but also carries the
 * service name, which the view omits: a history export without "what was done" is a column of dates,
 * not something a master can actually reuse in another system.
 *
 * Bounded by [maxRows] and ordered newest-first, so an oversized base yields the most useful slice
 * rather than an OOM.
 */
interface ClientVisitExportRepository : Repository<com.qleex.clientnotes.entity.ClientNote, UUID> {

    @Query(
        nativeQuery = true,
        value = """
            SELECT client_id, (EXTRACT(EPOCH FROM starts_at) * 1000)::bigint AS starts_at_ms,
                   service_name, price_kopecks
            FROM (
                SELECT b.client_id,
                       b.starts_at,
                       COALESCE(ms.name, 'Визит') AS service_name,
                       b.service_price_snapshot_kopecks AS price_kopecks
                FROM bookings b
                LEFT JOIN master_services ms ON ms.id = b.service_id
                WHERE b.master_id = :masterId AND b.status = 'COMPLETED'
                UNION ALL
                SELECT iv.client_id, iv.starts_at, iv.service_name, iv.price_kopecks
                FROM imported_visit iv
                WHERE iv.master_id = :masterId
            ) v
            ORDER BY starts_at DESC
            LIMIT :maxRows
        """,
    )
    fun findVisitsForExport(
        @Param("masterId") masterId: UUID,
        @Param("maxRows") maxRows: Int,
    ): List<Array<Any>>
}
