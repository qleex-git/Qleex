package com.qleex.integration

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.finance.ExpenseService
import com.qleex.finance.FinanceReportService
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.inventory.entity.MaterialConsumption
import com.qleex.inventory.repository.MaterialConsumptionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * #11 финмодуль — the P&L must tie together booking income, BOM material cost (COGS), and expenses on
 * real Postgres: чистая прибыль = доход − материалы − расходы.
 */
@TestPropertySource(properties = ["app.finance.expenses.enabled=true"])
class FinanceReportIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var financeReportService: FinanceReportService

    @Autowired lateinit var expenseService: ExpenseService

    @Autowired lateinit var bookingRepository: BookingRepository

    @Autowired lateinit var materialConsumptionRepository: MaterialConsumptionRepository

    @Test
    fun `profitLoss ties booking income, COGS and expenses`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        val now = Instant.now()
        val from = now.minus(5, ChronoUnit.DAYS)
        val to = now.plus(1, ChronoUnit.DAYS)

        // Income — one completed booking worth 1500 ₽.
        bookingRepository.saveAndFlush(
            Booking(
                client = setup.clientUser,
                master = master,
                service = service,
                startsAt = now.minus(2, ChronoUnit.DAYS),
                endsAt = now.minus(2, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ).apply { completedAt = now.minus(2, ChronoUnit.DAYS) },
        )
        // COGS — 50 ₽ of materials consumed.
        materialConsumptionRepository.save(
            MaterialConsumption(
                bookingId = null, masterId = setup.masterId, serviceId = null,
                materialCostKopecks = 5_000, consumedAt = now.minus(1, ChronoUnit.DAYS),
            ),
        )
        // Expense — 300 ₽ rent.
        expenseService.createExpense(setup.masterUser, UpsertExpenseDto(ExpenseCategory.RENT, 30_000, now.minus(1, ChronoUnit.DAYS)))

        val pnl = financeReportService.profitLoss(setup.masterUser, from, to)

        assertEquals(150_000, pnl.incomeKopecks)
        assertEquals(0, pnl.retailIncomeKopecks)
        assertEquals(5_000, pnl.materialCostKopecks)
        assertEquals(30_000, pnl.expensesKopecks)
        assertEquals(115_000, pnl.netProfitKopecks) // 150000 − 5000 − 30000
        assertEquals(30_000, pnl.expensesByCategory[ExpenseCategory.RENT])
    }

    @Test
    fun `monthlyNet returns a dense net-profit series ending with the current month`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        val now = Instant.now()

        // One completed 1500 ₽ booking in the current calendar month.
        bookingRepository.saveAndFlush(
            Booking(
                client = setup.clientUser,
                master = master,
                service = service,
                startsAt = now.minus(1, ChronoUnit.HOURS),
                endsAt = now,
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ).apply { completedAt = now },
        )
        // COGS + expense in the current month — exercises cogsByMonth + expensesByMonthAndCategory
        // (the native month-grouped queries) with real rows so their row casts are verified on PG.
        materialConsumptionRepository.save(
            MaterialConsumption(bookingId = null, masterId = setup.masterId, serviceId = null, materialCostKopecks = 5_000, consumedAt = now),
        )
        expenseService.createExpense(setup.masterUser, UpsertExpenseDto(ExpenseCategory.RENT, 30_000, now))

        val series = financeReportService.monthlyNet(setup.masterUser, 3)

        assertEquals(3, series.size) // dense, zero-filled
        val current = series.first { it.month == YearMonth.now(ZoneOffset.UTC).toString() }
        assertEquals(150_000, current.incomeKopecks)
        assertEquals(115_000, current.netProfitKopecks) // 150000 − 5000 COGS − 30000 expense
    }
}
