package com.qleex.integration

import com.qleex.finance.ExpenseService
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.repository.ExpenseEntryRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * #11 финмодуль — expense entries (V62) persist, list by period, and sum on real Postgres.
 */
@TestPropertySource(properties = ["app.finance.expenses.enabled=true"])
class ExpenseIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var expenseService: ExpenseService

    @Autowired lateinit var expenseRepository: ExpenseEntryRepository

    @Test
    fun `expenses persist, list within the period, and sum correctly`() {
        val setup = setupMasterWithSchedule()
        val u = setup.masterUser
        val now = Instant.now()

        expenseService.createExpense(u, UpsertExpenseDto(ExpenseCategory.RENT, 50_000, now.minus(2, ChronoUnit.DAYS), "Кресло"))
        expenseService.createExpense(u, UpsertExpenseDto(ExpenseCategory.MARKETING, 30_000, now.minus(1, ChronoUnit.DAYS)))
        // Outside the window (10 days ago) — must not be counted.
        expenseService.createExpense(u, UpsertExpenseDto(ExpenseCategory.OTHER, 99_000, now.minus(10, ChronoUnit.DAYS)))

        val from = now.minus(5, ChronoUnit.DAYS)
        val to = now.plus(1, ChronoUnit.DAYS)

        val list = expenseService.listExpenses(u, from, to)
        assertEquals(2, list.size, "only the two in-window expenses")
        assertEquals(80_000, expenseRepository.sumByMasterAndPeriod(setup.masterId, from, to))
    }
}
