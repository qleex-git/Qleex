package com.qleex.tax

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Tier 2 #6 «Налоговая копилка» (safe half). Computes a DISPLAYED НПД reserve over the master's
 * completed-booking income — no money is held (not custody → no e-money licence), so this is
 * rail-independent and can be flipped on ahead of payments.
 *
 * НПД rules (verified 2026, ФНС npd.nalog.ru): 4% on income from individuals (which is what platform
 * bookings are), dropping to 3% while the one-time 10 000 ₽ deduction (налоговый вычет) lasts; the
 * deduction is consumed at 1% of income. Annual income ceiling 2 400 000 ₽ — above it НПД status is
 * lost. Tax for a month is due by the 28th of the next month; an income-less month owes nothing.
 *
 * Estimate caveats (surfaced in the UI): based on PLATFORM bookings only and on booked prices (cash is
 * off-platform while payments are disabled); the authoritative figure is «Мой налог».
 */
@Service
class TaxReserveService(
    private val masterProfileRepository: MasterProfileRepository,
    private val taxProfileRepository: TaxProfileRepository,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {
    companion object {
        const val DEDUCTION_TOTAL_KOPECKS = 1_000_000L // 10 000 ₽ налоговый вычет
        const val ANNUAL_CEILING_KOPECKS = 240_000_000L // 2 400 000 ₽ НПД-лимит
        const val RATE_PERCENT = 4L // 4% с доходов от физлиц
        // NB: the 3% «discounted» rate is NOT a separate knob — it is DERIVED as 4% minus up to 1% covered
        // by the remaining 10 000 ₽ deduction (see computeReserve). A standalone constant was misleading.
        const val PAYMENT_DAY = 28 // НПД уплачивается до 28-го числа следующего месяца
        private val DEFAULT_ZONE = ZoneId.of("Europe/Moscow")
    }

    @Transactional(readOnly = true)
    fun getReserve(masterUser: User): TaxReserveDto {
        val master = resolveMaster(masterUser)
        val profile = taxProfileRepository.findById(requireNotNull(master.id)).orElse(null)
        return computeReserve(master, profile)
    }

    @Transactional
    fun updateSettings(masterUser: User, dto: UpdateTaxSettingsDto): TaxReserveDto {
        val master = resolveMaster(masterUser)
        val masterId = requireNotNull(master.id)
        val profile = taxProfileRepository.findById(masterId).orElseGet { TaxProfile(masterId = masterId) }
        dto.npdEnabled?.let { profile.npdEnabled = it }
        when {
            dto.clearDeduction == true -> profile.deductionRemainingKopecks = null
            dto.deductionRemainingRubles != null ->
                profile.deductionRemainingKopecks = (dto.deductionRemainingRubles * 100).coerceIn(0L, DEDUCTION_TOTAL_KOPECKS)
        }
        profile.updatedAt = Instant.now(clock)
        return computeReserve(master, taxProfileRepository.save(profile))
    }

    private fun resolveMaster(masterUser: User): MasterProfile =
        masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")

    private fun computeReserve(master: MasterProfile, profile: TaxProfile?): TaxReserveDto {
        val masterId = requireNotNull(master.id)
        val zone = runCatching { ZoneId.of(master.timezone) }.getOrDefault(DEFAULT_ZONE)
        val today = LocalDate.now(clock.withZone(zone))
        val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant()
        val monthEnd = today.withDayOfMonth(1).plusMonths(1).atStartOfDay(zone).toInstant()
        val yearStart = today.withDayOfYear(1).atStartOfDay(zone).toInstant()
        val yearEnd = today.withDayOfYear(1).plusYears(1).atStartOfDay(zone).toInstant()

        val monthIncome = bookingRepository.sumCompletedNetRevenueByMasterBetween(masterId, monthStart, monthEnd)
        val ytdIncome = bookingRepository.sumCompletedNetRevenueByMasterBetween(masterId, yearStart, yearEnd)

        // Remaining 10k deduction: master's authoritative override, else derived from YTD platform
        // income (consumed at 1%). A high earner derives ≈0 (→ 4%); a newcomer keeps it (→ 3%).
        val bonusRemaining = profile?.deductionRemainingKopecks
            ?: (DEDUCTION_TOTAL_KOPECKS - ytdIncome / 100).coerceAtLeast(0L)

        // НПД on this month's income: 4% minus up to 1% covered by the remaining deduction.
        val fullTax = monthIncome * RATE_PERCENT / 100
        val bonusUsed = minOf(monthIncome / 100, bonusRemaining)
        val monthReserve = (fullTax - bonusUsed).coerceAtLeast(0L)
        // The true blended rate for the month, rounded — shows 3% only when the deduction actually
        // covers the whole month, else ~4% (so a nearly-exhausted master isn't told to under-reserve).
        val effectiveRate = if (monthIncome > 0) {
            ((monthReserve * 100 + monthIncome / 2) / monthIncome).toInt()
        } else {
            RATE_PERCENT.toInt()
        }

        val ceilingUsedPercent = (ytdIncome * 100 / ANNUAL_CEILING_KOPECKS).coerceIn(0L, 100L).toInt()
        val nextDeadline = today.withDayOfMonth(1).plusMonths(1).withDayOfMonth(PAYMENT_DAY)

        return TaxReserveDto(
            npdEnabled = profile?.npdEnabled ?: false,
            currentMonthIncomeRubles = monthIncome / 100,
            currentMonthReserveRubles = monthReserve / 100,
            effectiveRatePercent = effectiveRate,
            ytdIncomeRubles = ytdIncome / 100,
            annualCeilingRubles = ANNUAL_CEILING_KOPECKS / 100,
            ceilingUsedPercent = ceilingUsedPercent,
            overCeiling = ytdIncome > ANNUAL_CEILING_KOPECKS,
            deductionRemainingRubles = bonusRemaining / 100,
            nextPaymentDeadline = nextDeadline,
        )
    }
}
