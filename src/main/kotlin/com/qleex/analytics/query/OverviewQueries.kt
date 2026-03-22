package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.deltaAbsolute
import com.qleex.analytics.dto.OverviewDto
import com.qleex.analytics.repository.AnalyticsEventRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Component
class OverviewQueries(
    em: EntityManager,
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val funnelQueries: FunnelQueries,
) : AnalyticsQuerySupport(em) {

    fun getOverview(period: AnalyticsPeriod): OverviewDto {
        val totalUsers = queryLong("SELECT COUNT(*) FROM users")
        val newUsers = countInPeriod("users", period)
        val prevNewUsers = countInComparison("users", period)

        val todayStart = LocalDate.now().atStartOfDay().toInstant(ZoneOffset.UTC)
        val todayEnd = LocalDate.now().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val activeUsersToday = analyticsEventRepository.countDistinctActiveUsers(todayStart, todayEnd)

        val totalBookings = queryLong("SELECT COUNT(*) FROM bookings")
        val bookingsInPeriod = countInPeriod("bookings", period)
        val prevBookings = countInComparison("bookings", period)

        val completedInPeriod = countInPeriod("bookings", period, "status = 'COMPLETED'")
        val completionRate = if (bookingsInPeriod > 0) completedInPeriod.toDouble() / bookingsInPeriod * 100 else 0.0
        val prevCompleted = countInComparison("bookings", period, "status = 'COMPLETED'")
        val prevCompletionRate = if (prevBookings > 0) prevCompleted.toDouble() / prevBookings * 100 else 0.0

        val activeMasters = queryLong("SELECT COUNT(*) FROM master_profiles WHERE is_active = true")
        val prevActiveMasters = queryLong(
            "SELECT COUNT(*) FROM master_profiles WHERE is_active = true AND created_at < ?1",
            period.fromInstant,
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

        val funnel = funnelQueries.getFunnel(period)

        return OverviewDto(
            totalUsers = totalUsers,
            newUsersInPeriod = newUsers,
            activeUsersToday = activeUsersToday,
            totalBookings = totalBookings,
            bookingsInPeriod = bookingsInPeriod,
            completionRate = completionRate,
            activeMasters = activeMasters,
            avgConfirmMinutes = avgConfirm,
            deltaUsers = deltaPercent(newUsers, prevNewUsers),
            deltaBookings = deltaPercent(bookingsInPeriod, prevBookings),
            deltaCompletionRate = deltaAbsolute(completionRate, prevCompletionRate),
            deltaMasters = deltaPercent(activeMasters, prevActiveMasters),
            funnelSummary = funnel,
        )
    }
}
