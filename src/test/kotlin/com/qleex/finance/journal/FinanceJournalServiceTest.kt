package com.qleex.finance.journal

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.bookings.MoneyLine
import com.qleex.finance.FinanceProperties
import com.qleex.finance.entity.ExpenseEntry
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.journal.dto.JournalDirection
import com.qleex.finance.journal.dto.JournalEntryType
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.inventory.InventoryProperties
import com.qleex.inventory.entity.MaterialConsumption
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import com.qleex.common.exception.NotFoundException
import java.time.Instant
import java.util.UUID

class FinanceJournalServiceTest {

    private val incomeQueries: MasterIncomeQueries = mock()
    private val consumptionRepository: MaterialConsumptionRepository = mock()
    private val expenseRepository: ExpenseEntryRepository = mock()
    private val masterProfileRepository: MasterProfileRepository = mock()

    private val userId = UUID.randomUUID()
    private val masterId = UUID.randomUUID()
    private val user: User = mock { on { id } doReturn userId }
    private val masterProfile: MasterProfile = mock { on { id } doReturn masterId }
    private val t0 = Instant.parse("2026-06-10T10:00:00Z")
    private val from = Instant.parse("2026-06-01T00:00:00Z")
    private val to = Instant.parse("2026-06-30T00:00:00Z")

    private fun service(inventoryOn: Boolean) = FinanceJournalService(
        incomeQueries, consumptionRepository, expenseRepository, masterProfileRepository,
        FinanceProperties(enabled = true), InventoryProperties(enabled = inventoryOn),
    )

    private fun primeCommon() {
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(masterProfile)
        whenever(incomeQueries.incomeLineItems(eq(masterId), any(), any()))
            .thenReturn(listOf(MoneyLine(UUID.randomUUID(), t0, 150_000)))
        whenever(incomeQueries.retailLineItems(eq(masterId), any(), any()))
            .thenReturn(listOf(MoneyLine(UUID.randomUUID(), t0.plusSeconds(60), 20_000)))
        whenever(
            consumptionRepository
                .findAllByMasterIdAndConsumedAtGreaterThanEqualAndConsumedAtLessThanOrderByConsumedAtDesc(eq(masterId), any(), any()),
        ).thenReturn(listOf(MaterialConsumption(bookingId = null, masterId = masterId, serviceId = null, materialCostKopecks = 5_000, consumedAt = t0.minusSeconds(60))))
    }

    @Test
    fun `inventory on - COGS counted, MATERIALS expense dropped (no double-count)`() {
        primeCommon()
        whenever(expenseRepository.findByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(
            listOf(
                ExpenseEntry(masterProfile, ExpenseCategory.MATERIALS, 40_000, t0), // dropped — superseded by COGS
                ExpenseEntry(masterProfile, ExpenseCategory.RENT, 30_000, t0),
            ),
        )

        val j = service(inventoryOn = true).journal(user, from, to)

        assertEquals(170_000, j.totalInKopecks) // 150000 + 20000 retail
        assertEquals(35_000, j.totalOutKopecks) // COGS 5000 + RENT 30000 (MATERIALS dropped)
        assertEquals(135_000, j.netKopecks)
        assertEquals(4, j.entries.size) // service, retail, COGS, RENT
        assertEquals(JournalDirection.OUT, j.entries.first { it.type == JournalEntryType.MATERIAL_COST }.direction)
    }

    @Test
    fun `inventory off - MATERIALS expense kept (it is the only material-cost home)`() {
        primeCommon()
        // off: no consumption rows in practice; here we keep the MATERIALS expense and still drop nothing
        whenever(
            consumptionRepository
                .findAllByMasterIdAndConsumedAtGreaterThanEqualAndConsumedAtLessThanOrderByConsumedAtDesc(eq(masterId), any(), any()),
        ).thenReturn(emptyList())
        whenever(expenseRepository.findByMasterAndPeriod(eq(masterId), any(), any())).thenReturn(
            listOf(ExpenseEntry(masterProfile, ExpenseCategory.MATERIALS, 40_000, t0)),
        )

        val j = service(inventoryOn = false).journal(user, from, to)

        assertEquals(170_000, j.totalInKopecks)
        assertEquals(40_000, j.totalOutKopecks) // MATERIALS expense kept
        assertEquals(130_000, j.netKopecks)
    }

    @Test
    fun `404 when the finance feature is disabled`() {
        val disabled = FinanceJournalService(
            incomeQueries, consumptionRepository, expenseRepository, masterProfileRepository,
            FinanceProperties(enabled = false), InventoryProperties(enabled = true),
        )
        assertThrows(NotFoundException::class.java) { disabled.journal(user, from, to) }
    }
}
