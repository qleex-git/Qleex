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

@Component
class RevenueQueries(
    em: EntityManager,
    private val moneyAggregation: MoneyAggregation,
) : AnalyticsQuerySupport(em) {

    fun getRevenueDashboard(period: AnalyticsPeriod): RevenueDashboardDto {
        val gmv = moneyAggregation.gmvKopecks(period)
        val prevGmv = moneyAggregation.gmvKopecks(
            AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1)),
        )
        val fees = moneyAggregation.platformFeesKopecks(period)
        val refunds = moneyAggregation.refundsKopecks(period)
        val netRevenue = moneyAggregation.netRevenueKopecks(period)
        val txCount = moneyAggregation.paymentCount(period)
        val avgTx = moneyAggregation.avgTransactionKopecks(period)

        val revenueByDay = moneyAggregation.revenueByDay(period)
        val timeline = zeroFilledTimeline(
            revenueByDay.map { it.date to it.gmvKopecks },
            period,
        ).map { RevenueTimelinePoint(date = it.first, gmvKopecks = it.second) }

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

        val topMastersByRevenue = topNStable(
            """
            SELECT mp.id, mp.display_name, mp.city,
                   COALESCE(SUM(p.captured_amount_kopecks), 0) AS gmv,
                   COALESCE(SUM(p.platform_fee_kopecks), 0) AS fees,
                   COUNT(*) AS tx_count
            FROM payments p
            JOIN bookings b ON b.id = p.booking_id
            JOIN master_profiles mp ON mp.id = b.master_id
            WHERE p.status = 'CAPTURED' AND p.captured_at >= ?1 AND p.captured_at < ?2
            GROUP BY mp.id, mp.display_name, mp.city
            """.trimIndent(),
            orderByMetric = "gmv",
            tiebreakerId = "mp.id",
            params = arrayOf(period.fromInstant, period.toInstant),
        ).map {
            MasterRevenueDto(
                masterId = it[0] as java.util.UUID,
                displayName = it[1] as String,
                city = it[2] as String,
                gmvKopecks = (it[3] as Number).toLong(),
                feesKopecks = (it[4] as Number).toLong(),
                transactionsCount = (it[5] as Number).toLong(),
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
            revenueTimeline = timeline,
            paymentMethodBreakdown = paymentMethodBreakdown,
            topMastersByRevenue = topMastersByRevenue,
        )
    }
}
