package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.CityMetrics
import com.qleex.analytics.dto.GeographicAnalyticsDto
import com.qleex.analytics.nativeQueryNullableRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class GeographicQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getGeographicAnalytics(period: AnalyticsPeriod): GeographicAnalyticsDto {
        val meta = AnalyticsResponseMeta.from(period)

        val rows = em.nativeQueryNullableRows(
            """SELECT LOWER(TRIM(COALESCE(mp.city, 'не указан'))) AS city_norm,
                 COUNT(b.id) AS bookings,
                 COALESCE(SUM(p.captured_amount_kopecks) FILTER(WHERE p.status = 'CAPTURED'), 0) AS revenue,
                 COUNT(DISTINCT b.master_id) AS masters
               FROM bookings b
               JOIN master_profiles mp ON mp.id = b.master_id
               LEFT JOIN payments p ON p.booking_id = b.id
               WHERE b.created_at >= ?1 AND b.created_at < ?2
               GROUP BY city_norm
               ORDER BY bookings DESC""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        // Comparison period for growth
        val prevRows = em.nativeQueryNullableRows(
            """SELECT LOWER(TRIM(COALESCE(mp.city, 'не указан'))) AS city_norm, COUNT(b.id) AS bookings
               FROM bookings b JOIN master_profiles mp ON mp.id = b.master_id
               WHERE b.created_at >= ?1 AND b.created_at < ?2
               GROUP BY city_norm""".trimIndent(),
            period.comparisonFromInstant, period.fromInstant,
        )
        val prevByCity = prevRows.associate { (it[0] as String) to (it[1] as Number).toLong() }

        val cities = rows.map { row ->
            val city = row[0] as String
            val bookings = (row[1] as Number).toLong()
            CityMetrics(
                city = city,
                bookings = bookings,
                revenueKopecks = (row[2] as Number).toLong(),
                masters = (row[3] as Number).toLong(),
                growthPercent = deltaPercent(bookings, prevByCity[city] ?: 0),
            )
        }

        return GeographicAnalyticsDto(meta = meta, cities = cities)
    }
}
