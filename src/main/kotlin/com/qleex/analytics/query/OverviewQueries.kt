package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.deltaAbsolute
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.OverviewDto
import com.qleex.analytics.repository.AnalyticsEventRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.ZoneOffset

@Component
class OverviewQueries(
    em: EntityManager,
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val funnelQueries: FunnelQueries,
    private val outcomeAggregator: BookingOutcomeAggregator,
    private val clock: java.time.Clock,
) : AnalyticsQuerySupport(em) {

    fun getOverview(period: AnalyticsPeriod): OverviewDto {
        // T1.1 — exclude master-created STUB contacts from the platform user-base counts.
        val totalUsers = queryLong("SELECT COUNT(*) FROM users WHERE contact_kind <> 'STUB'")
        val newUsers = countInPeriod("users", period, "contact_kind <> 'STUB'")
        val prevNewUsers = countInComparison("users", period, "contact_kind <> 'STUB'")

        val todayStart = LocalDate.now(clock).atStartOfDay().toInstant(ZoneOffset.UTC)
        val todayEnd = LocalDate.now(clock).plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val activeUsersToday = analyticsEventRepository.countDistinctActiveUsers(todayStart, todayEnd)

        val totalBookings = queryLong("SELECT COUNT(*) FROM bookings")
        val bookingsInPeriod = countInPeriod("bookings", period)
        val prevBookings = countInComparison("bookings", period)

        val outcome = outcomeAggregator.aggregate(period)
        val completionRate = outcome.completionRate
        val prevOutcome = outcomeAggregator.aggregate(AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1)))
        val prevCompletionRate = prevOutcome.completionRate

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
            meta = AnalyticsResponseMeta.from(period),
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
            deltaCompletionRate = if (completionRate != null && prevCompletionRate != null)
                deltaAbsolute(completionRate, prevCompletionRate) else null,
            deltaMasters = deltaPercent(activeMasters, prevActiveMasters),
            funnelSummary = funnel,
        )
    }
}
