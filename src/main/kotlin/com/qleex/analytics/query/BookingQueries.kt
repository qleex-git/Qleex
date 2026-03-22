package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.*
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate

@Component
class BookingQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getBookingAnalytics(period: AnalyticsPeriod): BookingAnalyticsDto {
        val breakdown = statusBreakdown("bookings", period)
        val total = breakdown.values.sum().coerceAtLeast(1)
        val completed = breakdown.getOrDefault("COMPLETED", 0L)
        val cancelled = breakdown.getOrDefault("CANCELLED", 0L)
        val noShow = breakdown.getOrDefault("NO_SHOW", 0L)

        val timelineRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d,
                   COUNT(*) AS created,
                   COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed,
                   COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled
            FROM bookings
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val timelineMap = timelineRaw.associate {
            (it[0] as LocalDate) to BookingTimelinePoint(
                date = it[0] as LocalDate,
                created = (it[1] as Number).toLong(),
                completed = (it[2] as Number).toLong(),
                cancelled = (it[3] as Number).toLong(),
            )
        }

        val timeline = buildList {
            var date = period.from
            val endExclusive = period.to.plusDays(1)
            while (date.isBefore(endExclusive)) {
                add(timelineMap[date] ?: BookingTimelinePoint(date = date, created = 0, completed = 0, cancelled = 0))
                date = date.plusDays(1)
            }
        }

        val avgLead = queryDoubleOrNull(
            """
            SELECT AVG(EXTRACT(EPOCH FROM (starts_at - created_at)) / 60)
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val avgConfirm = queryDoubleOrNull(
            """
            SELECT AVG(EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
            FROM bookings
            WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
              AND created_at >= ?1 AND created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val hoursRaw = em.nativeQueryRows(
            """
            SELECT EXTRACT(HOUR FROM starts_at AT TIME ZONE 'UTC')::int AS h, COUNT(*) AS c
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY h ORDER BY h
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val peakHours = hoursRaw.map { HourCount(hour = (it[0] as Number).toInt(), count = (it[1] as Number).toLong()) }

        val daysRaw = em.nativeQueryRows(
            """
            SELECT TRIM(TO_CHAR(starts_at, 'DAY')) AS d, COUNT(*) AS c
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY d ORDER BY c DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val peakDays = daysRaw.map { DayCount(day = it[0] as String, count = (it[1] as Number).toLong()) }

        return BookingAnalyticsDto(
            statusBreakdown = breakdown,
            timeline = timeline,
            avgLeadTimeMinutes = avgLead,
            avgConfirmTimeMinutes = avgConfirm,
            peakHours = peakHours,
            peakDays = peakDays,
            completionRate = completed.toDouble() / total * 100,
            cancellationRate = cancelled.toDouble() / total * 100,
            noShowRate = noShow.toDouble() / total * 100,
        )
    }
}
