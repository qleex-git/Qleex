package com.qleex.finance.dto

import com.qleex.finance.entity.ExpenseEntry
import com.qleex.finance.enums.ExpenseCategory
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/** Upper bound on a single expense — far above any real value (100M ₽), keeps sums clear of overflow. */
const val MAX_EXPENSE_KOPECKS: Long = 10_000_000_000L

data class UpsertExpenseDto(
    @field:NotNull val category: ExpenseCategory,
    @field:Min(0) @field:Max(MAX_EXPENSE_KOPECKS) val amountKopecks: Long,
    @field:NotNull val incurredAt: Instant,
    @field:Size(max = 300) val note: String? = null,
)

data class ExpenseDto(
    val id: UUID,
    val category: ExpenseCategory,
    val amountKopecks: Long,
    val incurredAt: Instant,
    val note: String?,
) {
    companion object {
        fun from(e: ExpenseEntry): ExpenseDto =
            ExpenseDto(e.id!!, e.category, e.amountKopecks, e.incurredAt, e.note)
    }
}

/**
 * P&L over a period: чистая прибыль = доход(услуги) + retail − материалы(COGS) − расходы. Income lines
 * are payment-independent (booking blend + retail). COGS is BOM material consumption; expenses are the
 * manual entries. The four components are exposed so the master sees the full breakdown.
 */
/** One month of the net-profit trend (sparkline). `month` is "YYYY-MM" (UTC). */
data class MonthlyPnlPointDto(
    val month: String,
    val netProfitKopecks: Long,
    val incomeKopecks: Long,
)

data class ProfitLossDto(
    val incomeKopecks: Long,
    val retailIncomeKopecks: Long,
    val materialCostKopecks: Long,
    val expensesKopecks: Long,
    val netProfitKopecks: Long,
    val expensesByCategory: Map<ExpenseCategory, Long>,
    // MoM deltas vs the equal-length preceding period (%, null when the previous base is 0 / non-positive).
    val deltaIncomePercent: Double? = null,
    val deltaNetProfitPercent: Double? = null,
    val deltaExpensesPercent: Double? = null,
)
