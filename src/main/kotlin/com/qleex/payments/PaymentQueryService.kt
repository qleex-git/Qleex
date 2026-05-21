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
        // B10 — pageable. Master earnings over a long window (annual report)
        // can return thousands of rows. Cap at 5000/page — anything larger
        // means the caller should narrow the period or use the streaming
        // CSV export endpoint.
        val payments = paymentRepository.findDepositsByMasterAndPeriod(
            masterId, from, to,
            org.springframework.data.domain.PageRequest.of(0, 5000),
        )
        val totalKopecks = payments.sumOf { (it.capturedAmountKopecks ?: it.amountKopecks).toLong() }
        val feeKopecks = payments.sumOf { it.platformFeeKopecks.toLong() }
        val payoutKopecks = payments.sumOf { it.masterPayoutKopecks.toLong() }
        val bookingsCount = payments.map { it.booking.id }.distinct().size
        return EarningsDto(
            totalKopecks = totalKopecks,
            total = totalKopecks / 100,
            platformFeeKopecks = feeKopecks,
            platformFee = feeKopecks / 100,
            payoutKopecks = payoutKopecks,
            payout = payoutKopecks / 100,
            bookingsCount = bookingsCount,
            avgCheckRubles = if (bookingsCount > 0) totalKopecks / 100 / bookingsCount else 0,
        )
    }

    fun getDailyRevenue(masterId: UUID, from: Instant, to: Instant, timezone: String): List<RevenueByDayDto> {
        val sparse = paymentRepository.findDailyRevenue(masterId, from, to, timezone)
        val sparseMap = sparse.associate {
            it.getDay().toLocalDate() to RevenueByDayDto(it.getDay().toLocalDate(), it.getTotalRubles(), it.getPaidBookingsCount())
        }
        val zone = safeZoneId(timezone)
        val fromDate = from.atZone(zone).toLocalDate()
        val toDate = to.atZone(zone).toLocalDate()
        return generateSequence(fromDate) { it.plusDays(1) }
            .takeWhile { it < toDate }
            .map { sparseMap[it] ?: RevenueByDayDto(it, 0L, 0) }
            .toList()
    }
}
