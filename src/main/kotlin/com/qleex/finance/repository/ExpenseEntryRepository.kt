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
}
