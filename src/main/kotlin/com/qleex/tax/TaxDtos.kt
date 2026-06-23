package com.qleex.tax

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import java.time.LocalDate

/**
 * The «Налоговая копилка» estimate — a DISPLAYED reserve (no money is held). All amounts in rubles.
 * `currentMonthReserveRubles` is what to set aside for НПД on this month's income; the authoritative
 * figure still comes from «Мой налог» (this is a planning estimate over platform bookings only).
 */
data class TaxReserveDto(
    val npdEnabled: Boolean,
    val currentMonthIncomeRubles: Long,
    /** Estimated НПД to set aside for the current month. */
    val currentMonthReserveRubles: Long,
    /** 3 while the 10 000 ₽ deduction still applies, else 4 (income from individuals). */
    val effectiveRatePercent: Int,
    val ytdIncomeRubles: Long,
    /** 2 400 000 — the annual НПД income ceiling. */
    val annualCeilingRubles: Long,
    val ceilingUsedPercent: Int,
    /** YTD income already exceeds the 2.4M ceiling → НПД status is at risk for the rest of the year. */
    val overCeiling: Boolean,
    val deductionRemainingRubles: Long,
    /** НПД for the current month is due by the 28th of next month. */
    val nextPaymentDeadline: LocalDate,
)

data class UpdateTaxSettingsDto(
    val npdEnabled: Boolean? = null,
    /** Authoritative remaining 10 000 ₽ deduction from «Мой налог»; null + clearDeduction=true → auto-derive. */
    @field:Min(0) @field:Max(10_000) val deductionRemainingRubles: Long? = null,
    val clearDeduction: Boolean? = null,
)
