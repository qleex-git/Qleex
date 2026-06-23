package com.qleex.finance.journal.dto

import java.time.Instant
import java.util.UUID

/** Kind of money operation in the journal. Each maps 1:1 to a P&L component so the feed reconciles to net. */
enum class JournalEntryType { SERVICE_INCOME, RETAIL_INCOME, MATERIAL_COST, EXPENSE }

/** Cash direction — IN raises net, OUT lowers it. */
enum class JournalDirection { IN, OUT }

/**
 * One line of the master's operations journal («касса/финдокументы»). `amountKopecks` is always positive;
 * [direction] carries the sign. [refId] points at the source row (booking / sale / consumption / expense)
 * for drill-down.
 */
data class JournalEntryDto(
    val occurredAt: Instant,
    val type: JournalEntryType,
    val direction: JournalDirection,
    val amountKopecks: Long,
    val label: String,
    val refId: UUID?,
)

/**
 * The master's money operations over a period, newest first, with totals. `netKopecks = totalIn − totalOut`
 * and reconciles EXACTLY to `ProfitLossDto.netProfitKopecks` for the same period (income + retail − COGS −
 * expenses), because every P&L component is emitted as line items here. Stock-unit movements and payroll are
 * intentionally excluded — they are not master cash events and would double-count.
 */
data class FinanceJournalDto(
    val entries: List<JournalEntryDto>,
    val totalInKopecks: Long,
    val totalOutKopecks: Long,
    val netKopecks: Long,
)
