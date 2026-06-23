package com.qleex.finance

import com.qleex.analytics.deltaPercent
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
import java.time.Duration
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
        val cur = computeRaw(masterId, from, to)

        // MoM delta vs the equal-length window immediately preceding [from, to). deltaPercent returns
        // null when the previous value is 0 (new master → "—", never ∞%). Net% is only meaningful over a
        // positive base, so it is suppressed (null) when the previous net was ≤ 0 to avoid a sign flip.
        val span = Duration.between(from, to)
        val prev = computeRaw(masterId, from.minus(span), from)

        return ProfitLossDto(
            incomeKopecks = cur.income,
            retailIncomeKopecks = cur.retail,
            materialCostKopecks = cur.cogs,
            expensesKopecks = cur.expensesTotal,
            netProfitKopecks = cur.net,
            expensesByCategory = cur.byCategory,
            deltaIncomePercent = deltaPercent(cur.income + cur.retail, prev.income + prev.retail),
            deltaNetProfitPercent = if (prev.net > 0) deltaPercent(cur.net, prev.net) else null,
            deltaExpensesPercent = deltaPercent(cur.expensesTotal, prev.expensesTotal),
        )
    }

    /** Raw P&L numbers for one period, before delta wiring. */
    private fun computeRaw(masterId: UUID, from: Instant, to: Instant): RawPnl {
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
        return RawPnl(income, retail, cogs, expensesTotal, income + retail - cogs - expensesTotal, byCategory)
    }

    private data class RawPnl(
        val income: Long,
        val retail: Long,
        val cogs: Long,
        val expensesTotal: Long,
        val net: Long,
        val byCategory: Map<ExpenseCategory, Long>,
    )

    private fun masterId(user: User): UUID {
        if (!properties.enabled) throw NotFoundException("Финмодуль недоступен")
        return (masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw NotFoundException("Мастер не найден")).id!!
    }
}
