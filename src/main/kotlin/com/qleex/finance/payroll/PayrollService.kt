package com.qleex.finance.payroll

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.payroll.dto.PayrollConfigDto
import com.qleex.finance.payroll.dto.PayrollStatementDto
import com.qleex.finance.payroll.dto.StaffPayrollRowDto
import com.qleex.finance.payroll.dto.UpsertPayrollConfigDto
import com.qleex.finance.payroll.entity.PayrollStatement
import com.qleex.finance.payroll.entity.SalonMasterPayroll
import com.qleex.finance.payroll.enums.PayrollSchemeType
import com.qleex.finance.payroll.repository.PayrollStatementRepository
import com.qleex.finance.payroll.repository.SalonMasterPayrollRepository
import com.qleex.finance.requireValidPeriod
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * #11 финмодуль — Фаза 4. Salon-owner-scoped payroll: per-staff earnings as management accounting,
 * attributed by `salon_master_id` (the actual performer), not the owner's `master_id`. Gated by
 * [PayrollProperties.enabled] (404 when off). The real payout is NOT here — it is gated by
 * `app.payments.enabled`; a statement only states «к выплате».
 */
@Service
class PayrollService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val payrollRepository: SalonMasterPayrollRepository,
    private val statementRepository: PayrollStatementRepository,
    private val incomeQueries: MasterIncomeQueries,
    private val properties: PayrollProperties,
) {

    @Transactional(readOnly = true)
    fun listStaff(user: User): List<StaffPayrollRowDto> {
        val salon = ownedSalon(user)
        val configByStaff = payrollRepository.findAllBySalonId(salon.id!!).associateBy { it.salonMasterId }
        return salonMasterRepository.findAllBySalonId(salon.id!!)
            .sortedBy { it.sortOrder }
            .map { sm ->
                StaffPayrollRowDto(
                    salonMasterId = sm.id!!,
                    displayName = sm.displayName,
                    isActive = sm.isActive,
                    config = configByStaff[sm.id]?.let { PayrollConfigDto.from(it) },
                )
            }
    }

    @Transactional
    fun upsertConfig(user: User, salonMasterId: UUID, dto: UpsertPayrollConfigDto): PayrollConfigDto {
        val salon = ownedSalon(user)
        ownedStaff(salonMasterId, salon)
        validateScheme(dto)
        // Atomic ON CONFLICT upsert — race-free for concurrent first-time writes (a read-then-save would
        // collide on the salon_master_id UNIQUE constraint and 500). Re-read to return the persisted row.
        payrollRepository.upsert(
            salonMasterId, salon.id!!, dto.schemeType.name, dto.percentBps, dto.salaryKopecks,
        )
        return PayrollConfigDto.from(requireNotNull(payrollRepository.findBySalonMasterId(salonMasterId)))
    }

    @Transactional
    fun generateStatement(user: User, salonMasterId: UUID, from: Instant, to: Instant): PayrollStatementDto {
        requireValidPeriod(from, to)
        val salon = ownedSalon(user)
        ownedStaff(salonMasterId, salon)
        val config = payrollRepository.findBySalonMasterId(salonMasterId)
            ?: throw BusinessRuleException("Сначала задайте схему оплаты для сотрудника")

        // One immutable statement per (staff, period). Pre-check handles the sequential case with a clear
        // message; saveAndFlush + the uq_payroll_stmt_staff_period unique index is the concurrency backstop.
        statementRepository.findBySalonMasterIdAndPeriodFromAndPeriodTo(salonMasterId, from, to)
            ?.let { throw BusinessRuleException("Ведомость за этот период уже сформирована") }

        val revenue = incomeQueries.incomeBySalonMaster(salonMasterId, from, to)
        val completed = incomeQueries.completedCountBySalonMaster(salonMasterId, from, to).toInt()
        val earned = earnedKopecks(config, revenue)

        val saved = try {
            statementRepository.saveAndFlush(
                PayrollStatement(
                    salonId = salon.id!!,
                    salonMasterId = salonMasterId,
                    periodFrom = from,
                    periodTo = to,
                    schemeType = config.schemeType,
                    percentBps = config.percentBps,
                    salaryKopecks = config.salaryKopecks,
                    serviceRevenueKopecks = revenue,
                    completedBookings = completed,
                    earnedKopecks = earned,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            throw BusinessRuleException("Ведомость за этот период уже сформирована")
        }
        return PayrollStatementDto.from(saved)
    }

    @Transactional(readOnly = true)
    fun listStatements(user: User, salonMasterId: UUID): List<PayrollStatementDto> {
        val salon = ownedSalon(user)
        ownedStaff(salonMasterId, salon)
        return statementRepository.findAllBySalonMasterIdOrderByGeneratedAtDesc(salonMasterId)
            .map { PayrollStatementDto.from(it) }
    }

    /** earned = % of realized revenue (basis points) or the flat salary. Integer kopecks, floor rounding. */
    private fun earnedKopecks(config: SalonMasterPayroll, revenueKopecks: Long): Long = when (config.schemeType) {
        PayrollSchemeType.PERCENT_OF_REVENUE ->
            revenueKopecks * requireNotNull(config.percentBps) / MAX_PERCENT_BPS_DIVISOR
        PayrollSchemeType.SALARY -> requireNotNull(config.salaryKopecks)
    }

    private fun validateScheme(dto: UpsertPayrollConfigDto) {
        when (dto.schemeType) {
            PayrollSchemeType.PERCENT_OF_REVENUE -> {
                if (dto.percentBps == null) throw BusinessRuleException("Для % от выручки укажите ставку (percentBps)")
                if (dto.salaryKopecks != null) throw BusinessRuleException("Для % от выручки оклад не задаётся")
            }
            PayrollSchemeType.SALARY -> {
                if (dto.salaryKopecks == null) throw BusinessRuleException("Для оклада укажите сумму (salaryKopecks)")
                if (dto.percentBps != null) throw BusinessRuleException("Для оклада ставка % не задаётся")
            }
        }
    }

    private fun ownedSalon(user: User): Salon {
        if (!properties.enabled) throw NotFoundException("ЗП недоступна")
        return salonRepository.findByOwnerId(requireNotNull(user.id)) ?: throw NotFoundException("Салон не найден")
    }

    /** Negative-authz gate: the staff member must belong to THIS owner's salon, else 404 (no cross-salon leak). */
    private fun ownedStaff(salonMasterId: UUID, salon: Salon): SalonMaster {
        val sm = salonMasterRepository.findById(salonMasterId).orElse(null)
            ?: throw NotFoundException("Сотрудник не найден")
        if (sm.salon.id != salon.id) throw NotFoundException("Сотрудник не найден")
        return sm
    }

    private companion object {
        const val MAX_PERCENT_BPS_DIVISOR = 10_000L
    }
}
