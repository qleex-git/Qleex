package com.qleex.finance.journal

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.FinanceProperties
import com.qleex.finance.enums.ExpenseCategory
import com.qleex.finance.journal.dto.FinanceJournalDto
import com.qleex.finance.journal.dto.JournalDirection
import com.qleex.finance.journal.dto.JournalEntryDto
import com.qleex.finance.journal.dto.JournalEntryType
import com.qleex.finance.repository.ExpenseEntryRepository
import com.qleex.finance.requireValidPeriod
import com.qleex.inventory.InventoryProperties
import com.qleex.inventory.repository.MaterialConsumptionRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * #11 финмодуль — Фаза 6. Unified money-operations journal («касса/финдокументы») for a master: a single
 * chronological feed of every P&L-relevant cash event (service income, retail income, material COGS,
 * expenses) with totals. Read-only aggregator over existing tables — no new storage. Gated by
 * [FinanceProperties.enabled] (404 when off). Mirrors [com.qleex.finance.FinanceReportService] exactly so
 * `netKopecks` ties to the P&L: COGS lines are always included (mirrors the unconditional sumCost), and
 * MATERIALS expense rows are dropped only when inventory is on (superseded by COGS — the double-count fix).
 */
@Service
class FinanceJournalService(
    private val incomeQueries: MasterIncomeQueries,
    private val consumptionRepository: MaterialConsumptionRepository,
    private val expenseRepository: ExpenseEntryRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val properties: FinanceProperties,
    private val inventoryProperties: InventoryProperties,
) {

    @Transactional(readOnly = true)
    fun journal(user: User, from: Instant, to: Instant): FinanceJournalDto {
        requireValidPeriod(from, to)
        val masterId = masterId(user)
        val entries = ArrayList<JournalEntryDto>()

        incomeQueries.incomeLineItems(masterId, from, to).forEach {
            entries += JournalEntryDto(it.occurredAt, JournalEntryType.SERVICE_INCOME, JournalDirection.IN, it.amountKopecks, "Услуга", it.refId)
        }
        incomeQueries.retailLineItems(masterId, from, to).forEach {
            entries += JournalEntryDto(it.occurredAt, JournalEntryType.RETAIL_INCOME, JournalDirection.IN, it.amountKopecks, "Розница", it.refId)
        }
        // COGS lines are included unconditionally to mirror FinanceReportService (which always subtracts
        // sumCost): consumption rows exist only where the warehouse was actually used, so this is correct
        // regardless of the current flag and keeps netKopecks tied to the P&L.
        consumptionRepository
            .findAllByMasterIdAndConsumedAtGreaterThanEqualAndConsumedAtLessThanOrderByConsumedAtDesc(masterId, from, to)
            .forEach {
                entries += JournalEntryDto(it.consumedAt, JournalEntryType.MATERIAL_COST, JournalDirection.OUT, it.materialCostKopecks, "Материалы (себестоимость)", it.id)
            }
        expenseRepository.findByMasterAndPeriod(masterId, from, to)
            .filterNot { inventoryProperties.enabled && it.category == ExpenseCategory.MATERIALS }
            .forEach {
                entries += JournalEntryDto(it.incurredAt, JournalEntryType.EXPENSE, JournalDirection.OUT, it.amountKopecks, it.category.name, it.id)
            }

        entries.sortByDescending { it.occurredAt }
        val totalIn = entries.filter { it.direction == JournalDirection.IN }.sumOf { it.amountKopecks }
        val totalOut = entries.filter { it.direction == JournalDirection.OUT }.sumOf { it.amountKopecks }
        return FinanceJournalDto(entries, totalIn, totalOut, totalIn - totalOut)
    }

    private fun masterId(user: User): UUID {
        if (!properties.enabled) throw NotFoundException("Финмодуль недоступен")
        return (masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw NotFoundException("Мастер не найден")).id!!
    }
}
