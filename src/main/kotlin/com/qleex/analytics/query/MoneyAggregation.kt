package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

/**
 * Finance-safe money aggregation queries.
 *
 * CONTRACT:
 * - GMV = SUM(captured_amount_kopecks) WHERE status='CAPTURED', period by captured_at.
 *   NOT created_at (intent time), NOT amount_kopecks (intended amount, may differ from captured).
 * - REFUNDS = SUM(amount_kopecks) WHERE status='REFUNDED', period by updated_at.
 *   Refund attributed to period of refund, NOT capture period. Cross-period refunds are valid.
 * - PLATFORM_FEES = SUM(platform_fee_kopecks) WHERE status='CAPTURED', period by captured_at.
 * - NET_CAPTURED = GMV - REFUNDS (same period). May be negative if refunds exceed captures.
 * - NET_REVENUE = PLATFORM_FEES - REFUNDS.
 * - AVG_TRANSACTION = GMV / COUNT(CAPTURED) in period. Zero if no transactions.
 * - PAYOUTS = SUM(master_payout_kopecks) WHERE status='CAPTURED', period by captured_at.
 *
 * All money in kopecks (Long). Display layer converts ÷100 to rubles.
 */
@Component
class MoneyAggregation(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun gmvKopecks(period: AnalyticsPeriod): Long = sumKopecksInPeriod(
        column = MetricDefinitions.GMV_COLUMN,
        timestampColumn = MetricDefinitions.GMV_TIMESTAMP,
        period = period,
        extraWhere = "status = 'CAPTURED'",
    )

    fun refundsKopecks(period: AnalyticsPeriod): Long = sumKopecksInPeriod(
        column = "amount_kopecks",
        timestampColumn = MetricDefinitions.REFUND_TIMESTAMP,
        period = period,
        extraWhere = "status = 'REFUNDED'",
    )

    fun platformFeesKopecks(period: AnalyticsPeriod): Long = sumKopecksInPeriod(
        column = MetricDefinitions.PLATFORM_FEE_COLUMN,
        timestampColumn = MetricDefinitions.GMV_TIMESTAMP,
        period = period,
        extraWhere = "status = 'CAPTURED'",
    )

    fun masterPayoutsKopecks(period: AnalyticsPeriod): Long = sumKopecksInPeriod(
        column = MetricDefinitions.MASTER_PAYOUT_COLUMN,
        timestampColumn = MetricDefinitions.GMV_TIMESTAMP,
        period = period,
        extraWhere = "status = 'CAPTURED'",
    )

    fun netRevenueKopecks(period: AnalyticsPeriod): Long =
        platformFeesKopecks(period) - refundsKopecks(period)

    fun paymentCount(period: AnalyticsPeriod): Long = queryLong(
        "SELECT COUNT(*) FROM payments WHERE captured_at >= ?1 AND captured_at < ?2 AND status = 'CAPTURED'",
        period.fromInstant, period.toInstant,
    )

    fun avgTransactionKopecks(period: AnalyticsPeriod): Long {
        val count = paymentCount(period)
        if (count == 0L) return 0L
        return gmvKopecks(period) / count
    }

    fun revenueByDay(period: AnalyticsPeriod): List<DailyRevenue> {
        @Suppress("UNCHECKED_CAST")
        val rows = em.nativeQueryRows(
            """
            SELECT DATE(captured_at AT TIME ZONE 'UTC') AS d,
                   COALESCE(SUM(captured_amount_kopecks), 0) AS gmv,
                   COALESCE(SUM(platform_fee_kopecks), 0) AS fees,
                   COUNT(*) AS tx_count
            FROM payments
            WHERE captured_at >= ?1 AND captured_at < ?2 AND status = 'CAPTURED'
            GROUP BY DATE(captured_at AT TIME ZONE 'UTC') ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        return rows.map {
            DailyRevenue(
                date = it[0] as java.time.LocalDate,
                gmvKopecks = (it[1] as Number).toLong(),
                platformFeeKopecks = (it[2] as Number).toLong(),
                transactionCount = (it[3] as Number).toLong(),
            )
        }
    }

    fun gmvKopecksForMaster(masterId: java.util.UUID, period: AnalyticsPeriod): Long = queryLong(
        """SELECT COALESCE(SUM(p.captured_amount_kopecks), 0)
           FROM payments p JOIN bookings b ON p.booking_id = b.id
           WHERE b.master_id = ?1 AND p.captured_at >= ?2 AND p.captured_at < ?3 AND p.status = 'CAPTURED'""".trimIndent(),
        masterId, period.fromInstant, period.toInstant,
    )

    data class DailyRevenue(
        val date: java.time.LocalDate,
        val gmvKopecks: Long,
        val platformFeeKopecks: Long,
        val transactionCount: Long,
    )
}
