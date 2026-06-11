package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.MasterRevenueDto
import com.qleex.analytics.dto.PaymentMethodBreakdown
import com.qleex.analytics.dto.RevenueDashboardDto
import com.qleex.analytics.dto.RevenueTimelinePoint
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

@Component
class RevenueQueries(
    em: EntityManager,
    private val moneyAggregation: MoneyAggregation,
    private val bookingRevenue: BookingRevenueQueries,
    private val payoutAnalytics: PayoutAnalyticsQueries,
) : AnalyticsQuerySupport(em) {

    // Single read snapshot so the headline numbers and the timeline (12+ queries) are
    // consistent — otherwise a booking completing mid-request makes the chart not add up.
    @Transactional(readOnly = true)
    fun getRevenueDashboard(period: AnalyticsPeriod): RevenueDashboardDto {
        val comparisonPeriod = AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1))

        val gmv = moneyAggregation.gmvKopecks(period)
        val prevGmv = moneyAggregation.gmvKopecks(comparisonPeriod)
        val fees = moneyAggregation.platformFeesKopecks(period)
        val refunds = moneyAggregation.refundsKopecks(period)
        val netRevenue = moneyAggregation.netRevenueKopecks(period)
        val txCount = moneyAggregation.paymentCount(period)
        val avgTx = moneyAggregation.avgTransactionKopecks(period)

        // Booking-derived realized revenue — "по броням". Real numbers offline (no payments).
        val grossRevenue = bookingRevenue.grossKopecks(period)
        val prevGrossRevenue = bookingRevenue.grossKopecks(comparisonPeriod)
        val discounts = bookingRevenue.discountsKopecks(period)
        val giftCards = bookingRevenue.giftCardsKopecks(period)
        val netBooked = grossRevenue - discounts - giftCards
        // Commission not charged in the current model → master net == gross.
        val platformCommission = 0L
        val masterNet = grossRevenue - platformCommission
        val bookedPipeline = bookingRevenue.bookedPipelineKopecks()
        val noShowLost = bookingRevenue.noShowLostGrossKopecks(period)
        val noShowCount = bookingRevenue.noShowCount(period)

        // Payout settlement — the only source of paid / unpaid. Real 0 offline.
        val paidOut = payoutAnalytics.paidOutKopecks(period)
        val pendingPayout = payoutAnalytics.pendingPayoutKopecks()

        // Merge payment + booking timelines on the same UTC day bucket so the lines align.
        // zeroFilledTimeline emits a row for every day in [from, to], so booking-only days
        // (gross but no GMV) are covered via the grossByDay lookup below — no date is dropped.
        val gmvByDay = moneyAggregation.revenueByDay(period).associate { it.date to it.gmvKopecks }
        val grossByDay = bookingRevenue.grossByDay(period).toMap()
        val timeline = zeroFilledTimeline(
            gmvByDay.entries.map { it.key to it.value },
            period,
        ).map {
            RevenueTimelinePoint(
                date = it.first,
                gmvKopecks = it.second,
                masterRevenueGrossKopecks = grossByDay[it.first] ?: 0L,
            )
        }

        val paymentMethodBreakdown = em.nativeQueryRows(
            """
            SELECT COALESCE(payment_method_type, 'UNKNOWN'), COUNT(*), COALESCE(SUM(captured_amount_kopecks), 0)
            FROM payments
            WHERE captured_at >= ?1 AND captured_at < ?2 AND status = 'CAPTURED'
            GROUP BY payment_method_type ORDER BY COUNT(*) DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        ).map {
            PaymentMethodBreakdown(
                method = it[0] as String,
                count = (it[1] as Number).toLong(),
                amountKopecks = (it[2] as Number).toLong(),
            )
        }

        // Per-master payment settlement (single GROUP BY, no N+1) → merged by masterId below.
        val paymentByMaster = em.nativeQueryRows(
            """
            SELECT mp.id, COALESCE(SUM(p.captured_amount_kopecks), 0) AS gmv,
                   COALESCE(SUM(p.platform_fee_kopecks), 0) AS fees,
                   COUNT(*) AS tx_count
            FROM payments p
            JOIN bookings b ON b.id = p.booking_id
            JOIN master_profiles mp ON mp.id = b.master_id
            WHERE p.status = 'CAPTURED' AND p.captured_at >= ?1 AND p.captured_at < ?2
            GROUP BY mp.id
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        ).associate { (it[0] as java.util.UUID) to Triple((it[1] as Number).toLong(), (it[2] as Number).toLong(), (it[3] as Number).toLong()) }

        // Rank top masters by realized gross (booking-derived) — works offline AND online.
        val topMastersByRevenue = topNStable(
            """
            SELECT mp.id, mp.display_name, mp.city,
                   COALESCE(SUM(b.service_price_snapshot_kopecks), 0) AS gross
            FROM bookings b
            JOIN master_profiles mp ON mp.id = b.master_id
            WHERE b.status = 'COMPLETED' AND b.completed_at >= ?1 AND b.completed_at < ?2
            GROUP BY mp.id, mp.display_name, mp.city
            """.trimIndent(),
            orderByMetric = "gross",
            tiebreakerId = "mp.id",
            params = arrayOf(period.fromInstant, period.toInstant),
        ).map {
            val masterId = it[0] as java.util.UUID
            val payment = paymentByMaster[masterId]
            MasterRevenueDto(
                masterId = masterId,
                displayName = it[1] as String,
                city = it[2] as String,
                gmvKopecks = payment?.first ?: 0L,
                feesKopecks = payment?.second ?: 0L,
                transactionsCount = payment?.third ?: 0L,
                masterRevenueGrossKopecks = (it[3] as Number).toLong(),
            )
        }

        return RevenueDashboardDto(
            meta = AnalyticsResponseMeta.from(period),
            gmvKopecks = gmv,
            platformFeesKopecks = fees,
            refundsKopecks = refunds,
            netRevenueKopecks = netRevenue,
            transactionCount = txCount,
            avgTransactionKopecks = avgTx,
            deltaGmv = deltaPercent(gmv, prevGmv),
            masterRevenueGrossKopecks = grossRevenue,
            discountsKopecks = discounts,
            giftCardsKopecks = giftCards,
            netBookedKopecks = netBooked,
            platformCommissionKopecks = platformCommission,
            masterNetKopecks = masterNet,
            bookedPipelineKopecks = bookedPipeline,
            noShowLostGrossKopecks = noShowLost,
            noShowCount = noShowCount,
            masterPaidOutKopecks = paidOut,
            masterPendingPayoutKopecks = pendingPayout,
            deltaMasterRevenueGross = deltaPercent(grossRevenue, prevGrossRevenue),
            revenueTimeline = timeline,
            paymentMethodBreakdown = paymentMethodBreakdown,
            topMastersByRevenue = topMastersByRevenue,
        )
    }
}
