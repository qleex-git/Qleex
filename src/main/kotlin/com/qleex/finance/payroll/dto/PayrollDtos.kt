package com.qleex.finance.payroll.dto

import com.qleex.finance.payroll.entity.PayrollStatement
import com.qleex.finance.payroll.entity.SalonMasterPayroll
import com.qleex.finance.payroll.enums.PayrollSchemeType
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.util.UUID

/** 100% in basis points — upper bound for a commission rate. */
const val MAX_PERCENT_BPS: Int = 10_000

/** Upper bound on a salary entry — far above any real value (100M ₽), keeps statement sums clear of overflow. */
const val MAX_SALARY_KOPECKS: Long = 10_000_000_000L

/**
 * Set a staff member's earnings scheme. Cross-field rules (percentBps required for PERCENT_OF_REVENUE,
 * salaryKopecks for SALARY) are enforced in the service so the 400/violation message is explicit.
 */
data class UpsertPayrollConfigDto(
    @field:NotNull val schemeType: PayrollSchemeType,
    @field:Min(0) @field:Max(MAX_PERCENT_BPS.toLong()) val percentBps: Int? = null,
    @field:Min(0) @field:Max(MAX_SALARY_KOPECKS) val salaryKopecks: Long? = null,
)

data class PayrollConfigDto(
    val salonMasterId: UUID,
    val schemeType: PayrollSchemeType,
    val percentBps: Int?,
    val salaryKopecks: Long?,
) {
    companion object {
        fun from(c: SalonMasterPayroll): PayrollConfigDto =
            PayrollConfigDto(c.salonMasterId, c.schemeType, c.percentBps, c.salaryKopecks)
    }
}

/** One staff row for the owner's «Команда · ЗП» list: who they are + their scheme (null = unset). */
data class StaffPayrollRowDto(
    val salonMasterId: UUID,
    val displayName: String,
    val isActive: Boolean,
    val config: PayrollConfigDto?,
)

data class PayrollStatementDto(
    val id: UUID,
    val salonMasterId: UUID,
    val periodFrom: Instant,
    val periodTo: Instant,
    val schemeType: PayrollSchemeType,
    val percentBps: Int?,
    val salaryKopecks: Long?,
    val serviceRevenueKopecks: Long,
    val completedBookings: Int,
    val earnedKopecks: Long,
    val generatedAt: Instant,
) {
    companion object {
        fun from(s: PayrollStatement): PayrollStatementDto = PayrollStatementDto(
            id = s.id!!,
            salonMasterId = s.salonMasterId,
            periodFrom = s.periodFrom,
            periodTo = s.periodTo,
            schemeType = s.schemeType,
            percentBps = s.percentBps,
            salaryKopecks = s.salaryKopecks,
            serviceRevenueKopecks = s.serviceRevenueKopecks,
            completedBookings = s.completedBookings,
            earnedKopecks = s.earnedKopecks,
            generatedAt = s.generatedAt,
        )
    }
}
