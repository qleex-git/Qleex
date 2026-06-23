package com.qleex.finance.repository

import com.qleex.finance.entity.ExpenseEntry
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface ExpenseEntryRepository : JpaRepository<ExpenseEntry, UUID> {

    /** Ownership-scoped lookup — never load another master's expense by raw id. */
    fun findByIdAndMasterId(id: UUID, masterId: UUID): ExpenseEntry?

    /** A master's expenses in `[from, to)` (by `incurredAt`), newest first. */
    @Query(
        "SELECT e FROM ExpenseEntry e WHERE e.master.id = :masterId " +
            "AND e.incurredAt >= :from AND e.incurredAt < :to ORDER BY e.incurredAt DESC",
    )
    fun findByMasterAndPeriod(
        @Param("masterId") masterId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<ExpenseEntry>

    /** Total expense amount (kopecks) for a master in `[from, to)` (by `incurredAt`). */
    @Query(
        "SELECT COALESCE(SUM(e.amountKopecks), 0) FROM ExpenseEntry e WHERE e.master.id = :masterId " +
            "AND e.incurredAt >= :from AND e.incurredAt < :to",
    )
    fun sumByMasterAndPeriod(
        @Param("masterId") masterId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Long

    /** Per-(month, category) expense sums for a master in `[from, to)` (UTC month "YYYY-MM") — trend sparkline. */
    @Query(
        value = "SELECT to_char(date_trunc('month', incurred_at), 'YYYY-MM') AS m, category, " +
            "COALESCE(SUM(amount_kopecks), 0) FROM expense_entries " +
            "WHERE master_id = :masterId AND incurred_at >= :from AND incurred_at < :to GROUP BY 1, 2",
        nativeQuery = true,
    )
    fun expensesByMonthAndCategory(
        @Param("masterId") masterId: UUID,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<Array<Any>>
}
