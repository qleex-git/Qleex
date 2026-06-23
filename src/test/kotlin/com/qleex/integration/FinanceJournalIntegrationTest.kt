package com.qleex.integration

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.finance.ExpenseService
import com.qleex.finance.FinanceReportService
import com.qleex.finance.dto.UpsertExpenseDto
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.journal.FinanceJournalService
import com.qleex.finance.journal.dto.JournalDirection
import com.qleex.finance.journal.dto.JournalEntryType
import com.qleex.inventory.entity.MaterialConsumption
import com.qleex.inventory.repository.MaterialConsumptionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * #11 финмодуль — Фаза 6: the operations journal must be a chronological feed whose net ties EXACTLY to the
 * P&L net for the same period (income + retail − COGS − expenses), on real Postgres.
 */
@TestPropertySource(properties = ["app.finance.expenses.enabled=true"])
class FinanceJournalIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var journalService: FinanceJournalService

    @Autowired lateinit var financeReportService: FinanceReportService

    @Autowired lateinit var expenseService: ExpenseService

    @Autowired lateinit var bookingRepository: BookingRepository

    @Autowired lateinit var materialConsumptionRepository: MaterialConsumptionRepository

    @Test
    fun `journal feed reconciles to the P&L net`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        val now = Instant.now()
        val from = now.minus(5, ChronoUnit.DAYS)
        val to = now.plus(1, ChronoUnit.DAYS)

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
        materialConsumptionRepository.save(
            MaterialConsumption(
                bookingId = null, masterId = setup.masterId, serviceId = null,
                materialCostKopecks = 5_000, consumedAt = now.minus(1, ChronoUnit.DAYS),
            ),
        )
        expenseService.createExpense(setup.masterUser, UpsertExpenseDto(ExpenseCategory.RENT, 30_000, now.minus(1, ChronoUnit.DAYS)))

        val journal = journalService.journal(setup.masterUser, from, to)
        val pnl = financeReportService.profitLoss(setup.masterUser, from, to)

        assertEquals(150_000, journal.totalInKopecks) // one service income line
        assertEquals(35_000, journal.totalOutKopecks) // COGS 5000 + expense 30000
        assertEquals(115_000, journal.netKopecks) // 150000 − 5000 − 30000
        assertEquals(pnl.netProfitKopecks, journal.netKopecks) // ties to the P&L exactly

        assertEquals(3, journal.entries.size)
        assertEquals(JournalEntryType.SERVICE_INCOME, journal.entries.first { it.direction == JournalDirection.IN }.type)
        // newest-first ordering
        val times = journal.entries.map { it.occurredAt }
        assertEquals(times.sortedDescending(), times)
    }
}
