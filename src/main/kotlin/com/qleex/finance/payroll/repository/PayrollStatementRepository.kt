package com.qleex.finance.payroll.repository

import com.qleex.finance.payroll.entity.PayrollStatement
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PayrollStatementRepository : JpaRepository<PayrollStatement, UUID> {
    fun findAllBySalonMasterIdOrderByGeneratedAtDesc(salonMasterId: UUID): List<PayrollStatement>
}
