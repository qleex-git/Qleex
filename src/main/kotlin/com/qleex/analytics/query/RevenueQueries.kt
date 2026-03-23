package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.*
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate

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

        return RevenueDashboardDto(
            gmvKopecks = gmv,
            platformFeesKopecks = fees,
            refundsKopecks = refunds,
            netRevenueKopecks = netRevenue,
            transactionCount = txCount,
            avgTransactionKopecks = avgTx,
            deltaGmv = deltaPercent(gmv, prevGmv),
            revenueTimeline = timeline,
            paymentMethodBreakdown = paymentMethodBreakdown,
        )
    }
}
