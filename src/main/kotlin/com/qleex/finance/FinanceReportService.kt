package com.qleex.finance

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.dto.ProfitLossDto
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * #11 финмодуль — P&L for a master over a period:
 *   чистая прибыль = доход(услуги, offline-safe) + retail − материалы(COGS) − расходы.
 * Ties the income blend (bookings), retail sales, BOM material consumption (COGS), and the manual
 * expense entries. Gated by [FinanceProperties.enabled] (404 when off).
 */
@Service
class FinanceReportService(
    private val incomeQueries: MasterIncomeQueries,
    private val consumptionRepository: MaterialConsumptionRepository,
    private val expenseRepository: ExpenseEntryRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val properties: FinanceProperties,
) {

    @Transactional(readOnly = true)
    fun profitLoss(user: User, from: Instant, to: Instant): ProfitLossDto {
        requireValidPeriod(from, to)
        val masterId = masterId(user)
        val income = incomeQueries.incomeKopecks(masterId, from, to)
        val retail = incomeQueries.retailIncomeKopecks(masterId, from, to)
        val cogs = consumptionRepository.sumCostByMasterAndPeriod(masterId, from, to)

        val expenses = expenseRepository.findByMasterAndPeriod(masterId, from, to)
        val expensesTotal = expenses.sumOf { it.amountKopecks }
        val byCategory = expenses.groupBy { it.category }.mapValues { (_, list) -> list.sumOf { it.amountKopecks } }

        return ProfitLossDto(
            incomeKopecks = income,
            retailIncomeKopecks = retail,
            materialCostKopecks = cogs,
            expensesKopecks = expensesTotal,
            netProfitKopecks = income + retail - cogs - expensesTotal,
            expensesByCategory = byCategory,
        )
    }

    private fun masterId(user: User): UUID {
        if (!properties.enabled) throw NotFoundException("Финмодуль недоступен")
        return (masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw NotFoundException("Мастер не найден")).id!!
    }
}
