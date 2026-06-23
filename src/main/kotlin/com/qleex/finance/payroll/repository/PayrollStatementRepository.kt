package com.qleex.finance.payroll.repository

import com.qleex.finance.payroll.entity.PayrollStatement
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface PayrollStatementRepository : JpaRepository<PayrollStatement, UUID> {
    fun findAllBySalonMasterIdOrderByGeneratedAtDesc(salonMasterId: UUID): List<PayrollStatement>

    /** Idempotency lookup — one statement per (staff, period); see uq_payroll_stmt_staff_period. */
    fun findBySalonMasterIdAndPeriodFromAndPeriodTo(
        salonMasterId: UUID,
        periodFrom: Instant,
        periodTo: Instant,
    ): PayrollStatement?
}
