package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.MasterAnalyticsDto
import com.qleex.analytics.dto.MasterRankingDto
import com.qleex.analytics.nativeQueryNullableRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.util.UUID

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
            SELECT mp.id, mp.display_name, mp.city,
                   COUNT(b.id) AS total,
                   COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED') AS completed,
                   COUNT(b.id) FILTER (WHERE b.status = 'CANCELLED' AND b.cancelled_by = 'MASTER') AS cancelled_master,
                   COUNT(b.id) FILTER (WHERE b.status = 'NO_SHOW') AS no_show,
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
            val masterId = row[0] as UUID
            val completedB = (row[4] as Number).toLong()
            val cancelledMaster = (row[5] as Number).toLong()
            val noShowB = (row[6] as Number).toLong()
            val denominator = completedB + cancelledMaster + noShowB
            MasterRankingDto(
                masterId = masterId,
                displayName = row[1] as String,
                city = row[2] as String,
                totalBookings = (row[3] as Number).toLong(),
                completedBookings = completedB,
                completionRate = safePercent(completedB, denominator, BookingOutcomeAggregator.BookingOutcome.COMPLETION_RATE_MIN_SAMPLE),
                avgResponseMinutes = (row[7] as? Number)?.toDouble(),
            )
        }

        return MasterAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            totalActive = totalActive,
            newInPeriod = newInPeriod,
            avgBookingsPerMaster = avgBookings,
            topMasters = topMasters,
        )
    }
}
