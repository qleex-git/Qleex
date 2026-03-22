package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.MasterAnalyticsDto
import com.qleex.analytics.dto.MasterRankingDto
import com.qleex.analytics.nativeQueryNullableRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class MasterQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getMasterAnalytics(period: AnalyticsPeriod): MasterAnalyticsDto {
        val totalActive = queryLong("SELECT COUNT(*) FROM master_profiles WHERE is_active = true")
        val newInPeriod = countInPeriod("master_profiles", period)

        val avgBookings = queryDoubleOrNull(
            """
            SELECT AVG(cnt) FROM (
                SELECT COUNT(*) AS cnt FROM bookings
                WHERE created_at >= ?1 AND created_at < ?2
                GROUP BY master_id
            ) sub
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        ) ?: 0.0

        val topRaw = em.nativeQueryNullableRows(
            """
            SELECT mp.display_name, mp.city,
                   COUNT(b.id) AS total,
                   COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED') AS completed,
                   AVG(EXTRACT(EPOCH FROM (b.updated_at - b.created_at)) / 60)
                       FILTER (WHERE b.status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')) AS avg_resp
            FROM master_profiles mp
            LEFT JOIN bookings b ON b.master_id = mp.id
                AND b.created_at >= ?1 AND b.created_at < ?2
            WHERE mp.is_active = true
            GROUP BY mp.id, mp.display_name, mp.city
            ORDER BY total DESC, mp.id ASC
            LIMIT 20
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val topMasters = topRaw.map { row ->
            val totalB = (row[2] as Number).toLong()
            val completedB = (row[3] as Number).toLong()
            MasterRankingDto(
                displayName = row[0] as String,
                city = row[1] as String,
                totalBookings = totalB,
                completedBookings = completedB,
                completionRate = if (totalB > 0) completedB.toDouble() / totalB * 100 else 0.0,
                avgResponseMinutes = (row[4] as? Number)?.toDouble(),
            )
        }

        return MasterAnalyticsDto(
            totalActive = totalActive,
            newInPeriod = newInPeriod,
            avgBookingsPerMaster = avgBookings,
            topMasters = topMasters,
        )
    }
}
