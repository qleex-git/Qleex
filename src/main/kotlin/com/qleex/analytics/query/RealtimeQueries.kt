package com.qleex.analytics.query

import com.qleex.analytics.dto.EventCount
import com.qleex.analytics.dto.RealtimeDto
import com.qleex.analytics.nativeQueryRows
import com.qleex.analytics.repository.AnalyticsEventRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Component
class RealtimeQueries(
    em: EntityManager,
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val clock: java.time.Clock,
) : AnalyticsQuerySupport(em) {

    fun getRealtime(): RealtimeDto {
        val now = Instant.now(clock)
        val fiveMinAgo = now.minusSeconds(300)
        val todayStart = LocalDate.now(clock).atStartOfDay().toInstant(ZoneOffset.UTC)

        val activeUsers = analyticsEventRepository.countDistinctActiveUsers(fiveMinAgo, now)

        val bookingsCreatedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE created_at >= ?1", todayStart,
        )
        val bookingsConfirmedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW') AND updated_at >= ?1",
            todayStart,
        )
        val bookingsCompletedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED' AND updated_at >= ?1", todayStart,
        )
        val pendingBookings = queryLong("SELECT COUNT(*) FROM bookings WHERE status = 'PENDING'")
        val eventsLast5 = queryLong(
            "SELECT COUNT(*) FROM analytics_events WHERE created_at >= ?1", fiveMinAgo,
        )

        val topEventsRaw = em.nativeQueryRows(
            """
            SELECT event_name, COUNT(*) AS c
            FROM analytics_events
            WHERE created_at >= ?1
            GROUP BY event_name ORDER BY c DESC LIMIT 10
            """.trimIndent(),
            fiveMinAgo,
        )

        val topEvents = topEventsRaw.map {
            EventCount(eventName = it[0] as String, count = (it[1] as Number).toLong())
        }

        return RealtimeDto(
            activeUsersNow = activeUsers,
            bookingsCreatedToday = bookingsCreatedToday,
            bookingsConfirmedToday = bookingsConfirmedToday,
            bookingsCompletedToday = bookingsCompletedToday,
            pendingBookings = pendingBookings,
            eventsLast5Min = eventsLast5,
            topEventsLast5Min = topEvents,
        )
    }
}
