package com.qleex.finance

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.dto.ProfitLossDto
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.inventory.InventoryProperties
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
    private val inventoryProperties: InventoryProperties,
) {

    @Transactional(readOnly = true)
    fun profitLoss(user: User, from: Instant, to: Instant): ProfitLossDto {
        requireValidPeriod(from, to)
        val masterId = masterId(user)
        val income = incomeQueries.incomeKopecks(masterId, from, to)
        val retail = incomeQueries.retailIncomeKopecks(masterId, from, to)
        val cogs = consumptionRepository.sumCostByMasterAndPeriod(masterId, from, to)

        // Material cost has one home: with the warehouse on it is COGS, so any MATERIALS expense rows
        // (only creatable while inventory was off — see ExpenseService guard) are superseded and dropped
        // from both the subtraction and the breakdown to avoid double-counting after a flag flip.
        val expenses = expenseRepository.findByMasterAndPeriod(masterId, from, to)
            .filterNot { inventoryProperties.enabled && it.category == ExpenseCategory.MATERIALS }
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
