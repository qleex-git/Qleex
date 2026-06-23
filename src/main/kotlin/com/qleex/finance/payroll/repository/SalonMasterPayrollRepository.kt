package com.qleex.finance.payroll.repository

import com.qleex.finance.payroll.entity.SalonMasterPayroll
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonMasterPayrollRepository : JpaRepository<SalonMasterPayroll, UUID> {
    fun findBySalonMasterId(salonMasterId: UUID): SalonMasterPayroll?
    fun findAllBySalonId(salonId: UUID): List<SalonMasterPayroll>
}
