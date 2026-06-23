package com.qleex.inventory.repository

import com.qleex.inventory.entity.MaterialConsumption
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface MaterialConsumptionRepository : JpaRepository<MaterialConsumption, UUID> {

    /** Idempotency guard — has this booking already been deducted (replay-safe)? */
    fun existsByBookingId(bookingId: UUID): Boolean

    /** Total COGS (kopecks) consumed by a master in `[from, to)` (by `consumed_at`) — for the P&L. */
    @Query(
        "SELECT COALESCE(SUM(c.materialCostKopecks), 0) FROM MaterialConsumption c " +
            "WHERE c.masterId = :masterId AND c.consumedAt >= :from AND c.consumedAt < :to",
    )
    fun sumCostByMasterAndPeriod(
        @Param("masterId") masterId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Long

    /** Per-consumption COGS lines for a master in `[from, to)` (newest first) — for the operations journal. */
    fun findAllByMasterIdAndConsumedAtGreaterThanEqualAndConsumedAtLessThanOrderByConsumedAtDesc(
        masterId: UUID,
        from: Instant,
        to: Instant,
    ): List<MaterialConsumption>

    /** COGS grouped by calendar month (UTC "YYYY-MM") for a master in `[from, to)` — for the P&L trend sparkline. */
    @Query(
        value = "SELECT to_char(date_trunc('month', consumed_at), 'YYYY-MM') AS m, " +
            "COALESCE(SUM(material_cost_kopecks), 0) FROM material_consumptions " +
            "WHERE master_id = :masterId AND consumed_at >= :from AND consumed_at < :to GROUP BY 1",
        nativeQuery = true,
    )
    fun cogsByMonth(
        @Param("masterId") masterId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<Array<Any>>
}
