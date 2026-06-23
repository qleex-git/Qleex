package com.qleex.payments

import com.qleex.common.time.safeZoneId
import com.qleex.payments.dto.EarningsDto
import com.qleex.payments.dto.RevenueByDayDto
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.repository.PaymentRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Read-only payment lookups and aggregation queries.
 *
 * **No side-effects**: every method is a pure read.
 */
@Service
@Transactional(readOnly = true)
class PaymentQueryService(
    private val paymentRepository: PaymentRepository,
    private val incomeQueries: com.qleex.bookings.MasterIncomeQueries,
) {

    fun findByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingId(bookingId)

    fun findDepositsByBookingIds(bookingIds: List<UUID>): Map<UUID, Payment> =
        paymentRepository.findByBookingIdInAndRole(bookingIds, PaymentRole.DEPOSIT)
            .associateBy { it.booking.id!! }

    fun findTipByBookingId(bookingId: UUID): Payment? =
        paymentRepository.findByBookingIdAndRole(bookingId, PaymentRole.TIP)

    fun findTipsByBookingIds(bookingIds: List<UUID>): Map<UUID, Payment> =
        if (bookingIds.isEmpty()) emptyMap()
        else paymentRepository.findByBookingIdInAndRole(bookingIds, PaymentRole.TIP)
            .associateBy { it.booking.id!! }

    fun findBookingIdsWithCapturedTip(bookingIds: List<UUID>): Set<UUID> =
        if (bookingIds.isEmpty()) emptySet()
        else paymentRepository.findBookingIdsWithCapturedTip(bookingIds)

    fun getEarnings(masterId: UUID, from: Instant, to: Instant): EarningsDto {
        // «Доход» = realized income (offline-safe per-booking blend) — counts completed bookings paid
        // offline (cash/transfer) too, so it is never ₽0 when app.payments.enabled is off. Platform
        // fee / payout are payment-settlement concepts and stay 0 without captured payments; the deposit
        // page (capped 5000) is read only for those two — total/count come from the income blend.
        val totalKopecks = incomeQueries.incomeKopecks(masterId, from, to)
        val bookingsCount = incomeQueries.completedCount(masterId, from, to).toInt()
        val capturedDeposits = paymentRepository.findDepositsByMasterAndPeriod(
            masterId, from, to,
            org.springframework.data.domain.PageRequest.of(0, 5000),
        )
        val feeKopecks = capturedDeposits.sumOf { it.platformFeeKopecks.toLong() }
        val payoutKopecks = capturedDeposits.sumOf { it.masterPayoutKopecks.toLong() }
        return EarningsDto(
            totalKopecks = totalKopecks,
            total = totalKopecks / 100,
            platformFeeKopecks = feeKopecks,
            platformFee = feeKopecks / 100,
            payoutKopecks = payoutKopecks,
            payout = payoutKopecks / 100,
            bookingsCount = bookingsCount,
            // Divide kopecks by count first (stay in kopecks), then ÷100 — minimises rounding loss
            // vs the reverse order, which discards up to 0.99 ₽ per booking.
            avgCheckRubles = if (bookingsCount > 0) totalKopecks / bookingsCount / 100 else 0,
        )
    }

    fun getDailyRevenue(masterId: UUID, from: Instant, to: Instant, timezone: String): List<RevenueByDayDto> {
        // Realized income per master-local day (offline-safe blend), zero-filled across the range.
        val sparseMap = incomeQueries.incomeByDay(masterId, from, to, timezone)
            .associate { it.date to RevenueByDayDto(it.date, it.incomeKopecks / 100, it.completedCount) }
        val zone = safeZoneId(timezone)
        val fromDate = from.atZone(zone).toLocalDate()
        val toDate = to.atZone(zone).toLocalDate()
        return generateSequence(fromDate) { it.plusDays(1) }
            .takeWhile { it < toDate }
            .map { sparseMap[it] ?: RevenueByDayDto(it, 0L, 0) }
            .toList()
    }
}
