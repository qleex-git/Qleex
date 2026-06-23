package com.qleex.finance

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.finance.entity.ExpenseEntry
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

class FinanceReportServiceTest {

    private val incomeQueries: MasterIncomeQueries = mock()
    private val consumptionRepository: MaterialConsumptionRepository = mock()
    private val expenseRepository: ExpenseEntryRepository = mock()
    private val masterProfileRepository: MasterProfileRepository = mock()
    private val service = FinanceReportService(
        incomeQueries, consumptionRepository, expenseRepository, masterProfileRepository,
        FinanceProperties(enabled = true), com.qleex.inventory.InventoryProperties(enabled = false),
    )

    private val userId = UUID.randomUUID()
    private val masterId = UUID.randomUUID()
    private val user: User = mock { on { id } doReturn userId }
    private val masterProfile: MasterProfile = mock { on { id } doReturn masterId }
    private val from = Instant.parse("2026-06-01T00:00:00Z")
    private val to = Instant.parse("2026-06-30T00:00:00Z")

    @Test
    fun `profitLoss = income + retail − COGS − expenses, with a per-category breakdown`() {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
        whenever(incomeQueries.incomeKopecks(eq(masterId), any(), any())).thenReturn(150_000)
        whenever(incomeQueries.retailIncomeKopecks(eq(masterId), any(), any())).thenReturn(80_000)
        whenever(consumptionRepository.sumCostByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(5_000)
        whenever(expenseRepository.findByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(
            listOf(
                ExpenseEntry(masterProfile, ExpenseCategory.RENT, 30_000, from),
                ExpenseEntry(masterProfile, ExpenseCategory.MARKETING, 20_000, from),
            ),
        )

        val pnl = service.profitLoss(user, from, to)

        assertEquals(150_000, pnl.incomeKopecks)
        assertEquals(80_000, pnl.retailIncomeKopecks)
        assertEquals(5_000, pnl.materialCostKopecks)
        assertEquals(50_000, pnl.expensesKopecks)
        assertEquals(175_000, pnl.netProfitKopecks) // 150000 + 80000 − 5000 − 50000
        assertEquals(30_000, pnl.expensesByCategory[ExpenseCategory.RENT])
        assertEquals(20_000, pnl.expensesByCategory[ExpenseCategory.MARKETING])
    }

    @Test
    fun `profitLoss attaches MoM deltas vs the preceding equal-length period`() {
        val prevFrom = from.minus(java.time.Duration.between(from, to))
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
        // current period
        whenever(incomeQueries.incomeKopecks(masterId, from, to)).thenReturn(150_000)
        whenever(incomeQueries.retailIncomeKopecks(masterId, from, to)).thenReturn(0)
        whenever(consumptionRepository.sumCostByMasterAndPeriod(masterId, from, to)).thenReturn(0)
        whenever(expenseRepository.findByMasterAndPeriod(masterId, from, to))
            .thenReturn(listOf(ExpenseEntry(masterProfile, ExpenseCategory.RENT, 30_000, from)))
        // preceding period
        whenever(incomeQueries.incomeKopecks(masterId, prevFrom, from)).thenReturn(100_000)
        whenever(incomeQueries.retailIncomeKopecks(masterId, prevFrom, from)).thenReturn(0)
        whenever(consumptionRepository.sumCostByMasterAndPeriod(masterId, prevFrom, from)).thenReturn(0)
        whenever(expenseRepository.findByMasterAndPeriod(masterId, prevFrom, from))
            .thenReturn(listOf(ExpenseEntry(masterProfile, ExpenseCategory.RENT, 20_000, prevFrom)))

        val pnl = service.profitLoss(user, from, to)

        assertEquals(50.0, pnl.deltaIncomePercent) // 150000 vs 100000
        assertEquals(50.0, pnl.deltaNetProfitPercent) // net 120000 vs 80000
        assertEquals(50.0, pnl.deltaExpensesPercent) // 30000 vs 20000
    }

    @Test
    fun `with the warehouse on, stale MATERIALS expense rows are dropped (COGS already covers them)`() {
        val withInventory = FinanceReportService(
            incomeQueries, consumptionRepository, expenseRepository, masterProfileRepository,
            FinanceProperties(enabled = true), com.qleex.inventory.InventoryProperties(enabled = true),
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
        whenever(incomeQueries.incomeKopecks(eq(masterId), any(), any())).thenReturn(150_000)
        whenever(incomeQueries.retailIncomeKopecks(eq(masterId), any(), any())).thenReturn(0)
        whenever(consumptionRepository.sumCostByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(5_000)
        whenever(expenseRepository.findByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(
            listOf(
                ExpenseEntry(masterProfile, ExpenseCategory.MATERIALS, 40_000, from), // superseded by COGS
                ExpenseEntry(masterProfile, ExpenseCategory.RENT, 30_000, from),
            ),
        )

        val pnl = withInventory.profitLoss(user, from, to)

        assertEquals(5_000, pnl.materialCostKopecks)
        assertEquals(30_000, pnl.expensesKopecks) // MATERIALS dropped, only RENT counts
        assertEquals(115_000, pnl.netProfitKopecks) // 150000 − 5000 − 30000, materials NOT double-subtracted
        assertEquals(null, pnl.expensesByCategory[ExpenseCategory.MATERIALS])
    }
}
