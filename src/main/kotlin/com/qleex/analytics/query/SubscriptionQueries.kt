package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.SubscriptionAnalyticsDto
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class SubscriptionQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getSubscriptionAnalytics(period: AnalyticsPeriod): SubscriptionAnalyticsDto {
        val meta = AnalyticsResponseMeta.from(period)

        // Plan distribution (current snapshot)
        val planRows = em.nativeQueryRows(
            """SELECT COALESCE(s.plan, 'FREE') AS plan, COUNT(*)
               FROM master_profiles mp
               LEFT JOIN subscriptions s ON s.master_id = mp.id AND s.status = 'ACTIVE'
               WHERE mp.is_active = true
               GROUP BY plan""".trimIndent(),
        )
        val planDistribution = planRows.associate { (it[0] as String) to (it[1] as Number).toLong() }

        // Commission revenue in period
        val commissionRevenue = queryLong(
            """SELECT COALESCE(SUM(p.platform_fee_kopecks), 0)
               FROM payments p
               WHERE p.captured_at >= ?1 AND p.captured_at < ?2 AND p.status = 'CAPTURED'""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        // Avg revenue per plan (current plan of masters who generated revenue)
        val avgRows = em.nativeQueryNullableRows(
            """SELECT COALESCE(s.plan, 'FREE') AS plan,
                 COALESCE(AVG(sub.rev), 0)::BIGINT AS avg_rev
               FROM (
                 SELECT b.master_id, SUM(p.platform_fee_kopecks) AS rev
                 FROM payments p JOIN bookings b ON p.booking_id = b.id
                 WHERE p.captured_at >= ?1 AND p.captured_at < ?2 AND p.status = 'CAPTURED'
                 GROUP BY b.master_id
               ) sub
               JOIN master_profiles mp ON mp.id = sub.master_id
               LEFT JOIN subscriptions s ON s.master_id = mp.id AND s.status = 'ACTIVE'
               GROUP BY plan""".trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val avgRevenue = avgRows.associate { (it[0] as String) to (it[1] as Number).toLong() }

        return SubscriptionAnalyticsDto(
            meta = meta,
            planDistribution = planDistribution,
            commissionRevenueKopecks = commissionRevenue,
            avgRevenuePerPlanKopecks = avgRevenue,
        )
    }
}
