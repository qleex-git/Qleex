package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.ServiceAnalyticsDto
import com.qleex.analytics.dto.ServiceRankingDto
import com.qleex.analytics.nativeQueryNullableRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class ServiceQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getServiceAnalytics(period: AnalyticsPeriod): ServiceAnalyticsDto {
        val raw = em.nativeQueryNullableRows(
            """
            SELECT ms.name,
                   COUNT(b.id) AS total,
                   COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED') AS completed,
                   AVG(ms.price_kopecks / 100) AS avg_price,
                   AVG(ms.duration_minutes) AS avg_dur
            FROM master_services ms
            LEFT JOIN bookings b ON b.service_id = ms.id
                AND b.created_at >= ?1 AND b.created_at < ?2
            GROUP BY ms.id, ms.name
            ORDER BY total DESC, ms.id ASC
            LIMIT 20
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val topServices = raw.map { row ->
            ServiceRankingDto(
                name = row[0] as String,
                totalBookings = (row[1] as Number).toLong(),
                completedBookings = (row[2] as Number).toLong(),
                // avgPrice widened Int→Long (money invariant); .toLong() truncates
                // identically to the prior .toInt() for non-negative money → rounding unchanged.
                avgPrice = (row[3] as? Number)?.toLong() ?: 0L,
                avgDurationMinutes = (row[4] as? Number)?.toInt() ?: 0,
            )
        }

        val avgPrice = queryDoubleOrNull(
            """
            SELECT AVG(ms.price_kopecks / 100)
            FROM master_services ms
            JOIN bookings b ON b.service_id = ms.id
            WHERE b.created_at >= ?1 AND b.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )?.toLong() ?: 0L

        val avgDuration = queryDoubleOrNull(
            """
            SELECT AVG(ms.duration_minutes)
            FROM master_services ms
            JOIN bookings b ON b.service_id = ms.id
            WHERE b.created_at >= ?1 AND b.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )?.toInt() ?: 0

        return ServiceAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            topServices = topServices,
            avgPrice = avgPrice,
            avgDurationMinutes = avgDuration,
        )
    }
}
