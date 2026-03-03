package com.qleex.analytics

import com.qleex.analytics.dto.*
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.repository.DailyStatRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Service
class AnalyticsService(
    private val em: EntityManager,
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val dailyStatRepository: DailyStatRepository,
) {

    fun getOverview(from: LocalDate, to: LocalDate): OverviewDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val periodDays = java.time.temporal.ChronoUnit.DAYS.between(from, to).coerceAtLeast(1)
        val prevFrom = from.minusDays(periodDays)
        val prevFromInstant = prevFrom.atStartOfDay().toInstant(ZoneOffset.UTC)

        val totalUsers = queryLong("SELECT COUNT(*) FROM users")
        val newUsers = queryLong("SELECT COUNT(*) FROM users WHERE created_at >= ?1 AND created_at < ?2", fromInstant, toInstant)
        val prevNewUsers = queryLong("SELECT COUNT(*) FROM users WHERE created_at >= ?1 AND created_at < ?2", prevFromInstant, fromInstant)

        val todayStart = LocalDate.now().atStartOfDay().toInstant(ZoneOffset.UTC)
        val todayEnd = LocalDate.now().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        val activeUsersToday = analyticsEventRepository.countDistinctActiveUsers(todayStart, todayEnd)

        val totalBookings = queryLong("SELECT COUNT(*) FROM bookings")
        val bookingsInPeriod = queryLong("SELECT COUNT(*) FROM bookings WHERE created_at >= ?1 AND created_at < ?2", fromInstant, toInstant)
        val prevBookings = queryLong("SELECT COUNT(*) FROM bookings WHERE created_at >= ?1 AND created_at < ?2", prevFromInstant, fromInstant)

        val completedInPeriod = queryLong("SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED' AND created_at >= ?1 AND created_at < ?2", fromInstant, toInstant)
        val completionRate = if (bookingsInPeriod > 0) completedInPeriod.toDouble() / bookingsInPeriod * 100 else 0.0
        val prevCompleted = queryLong("SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED' AND created_at >= ?1 AND created_at < ?2", prevFromInstant, fromInstant)
        val prevCompletionRate = if (prevBookings > 0) prevCompleted.toDouble() / prevBookings * 100 else 0.0

        val activeMasters = queryLong("SELECT COUNT(*) FROM master_profiles WHERE is_active = true")
        val prevActiveMasters = queryLong(
            "SELECT COUNT(*) FROM master_profiles WHERE is_active = true AND created_at < ?1", fromInstant
        )

        val avgConfirm = queryDoubleOrNull("""
            SELECT AVG(EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
            FROM bookings
            WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
              AND created_at >= ?1 AND created_at < ?2
        """.trimIndent(), fromInstant, toInstant)

        val funnel = getFunnel(from, to)

        return OverviewDto(
            totalUsers = totalUsers,
            newUsersInPeriod = newUsers,
            activeUsersToday = activeUsersToday,
            totalBookings = totalBookings,
            bookingsInPeriod = bookingsInPeriod,
            completionRate = completionRate,
            activeMasters = activeMasters,
            avgConfirmMinutes = avgConfirm,
            deltaUsers = delta(newUsers, prevNewUsers),
            deltaBookings = delta(bookingsInPeriod, prevBookings),
            deltaCompletionRate = if (prevCompletionRate > 0) completionRate - prevCompletionRate else null,
            deltaMasters = delta(activeMasters, prevActiveMasters),
            funnelSummary = funnel,
        )
    }

    fun getUserAnalytics(from: LocalDate, to: LocalDate): UserAnalyticsDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        val now = Instant.now()
        val dau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(86400), now)
        val wau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(604800), now)
        val mau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(2592000), now)

        @Suppress("UNCHECKED_CAST")
        val newUsersRaw = em.createNativeQuery("""
            SELECT DATE(created_at) AS d, COUNT(*) AS c
            FROM users
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val newUsersTimeline = newUsersRaw.map {
            TimelinePoint(date = (it[0] as LocalDate), value = (it[1] as Number).toLong())
        }

        @Suppress("UNCHECKED_CAST")
        val activeRaw = em.createNativeQuery("""
            SELECT DATE(created_at) AS d, COUNT(DISTINCT user_id) AS c
            FROM analytics_events
            WHERE user_id IS NOT NULL AND created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val activeUsersTimeline = activeRaw.map {
            TimelinePoint(date = (it[0] as LocalDate), value = (it[1] as Number).toLong())
        }

        @Suppress("UNCHECKED_CAST")
        val providerRaw = em.createNativeQuery("""
            SELECT provider, COUNT(DISTINCT user_id)
            FROM user_auth_identities GROUP BY provider
        """).resultList as List<Array<Any>>

        val usersByProvider = providerRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        @Suppress("UNCHECKED_CAST")
        val roleRaw = em.createNativeQuery("""
            SELECT role, COUNT(*) FROM users GROUP BY role
        """).resultList as List<Array<Any>>

        val usersByRole = roleRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        val retentionCohorts = getRetentionCohorts(from, to)

        return UserAnalyticsDto(
            dau = dau, wau = wau, mau = mau,
            newUsersTimeline = newUsersTimeline,
            activeUsersTimeline = activeUsersTimeline,
            usersByProvider = usersByProvider,
            usersByRole = usersByRole,
            retentionCohorts = retentionCohorts,
        )
    }

    fun getBookingAnalytics(from: LocalDate, to: LocalDate): BookingAnalyticsDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        @Suppress("UNCHECKED_CAST")
        val statusRaw = em.createNativeQuery("""
            SELECT status, COUNT(*) FROM bookings
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY status
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val statusBreakdown = statusRaw.associate { it[0] as String to (it[1] as Number).toLong() }
        val total = statusBreakdown.values.sum().coerceAtLeast(1)
        val completed = statusBreakdown.getOrDefault("COMPLETED", 0L)
        val cancelled = statusBreakdown.getOrDefault("CANCELLED", 0L)
        val noShow = statusBreakdown.getOrDefault("NO_SHOW", 0L)

        @Suppress("UNCHECKED_CAST")
        val timelineRaw = em.createNativeQuery("""
            SELECT DATE(created_at) AS d,
                   COUNT(*) AS created,
                   COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed,
                   COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled
            FROM bookings
            WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val timeline = timelineRaw.map {
            BookingTimelinePoint(
                date = (it[0] as LocalDate),
                created = (it[1] as Number).toLong(),
                completed = (it[2] as Number).toLong(),
                cancelled = (it[3] as Number).toLong(),
            )
        }

        val avgLead = queryDoubleOrNull("""
            SELECT AVG(EXTRACT(EPOCH FROM (starts_at - created_at)) / 60)
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
        """.trimIndent(), fromInstant, toInstant)

        val avgConfirm = queryDoubleOrNull("""
            SELECT AVG(EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
            FROM bookings
            WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
              AND created_at >= ?1 AND created_at < ?2
        """.trimIndent(), fromInstant, toInstant)

        @Suppress("UNCHECKED_CAST")
        val hoursRaw = em.createNativeQuery("""
            SELECT EXTRACT(HOUR FROM starts_at AT TIME ZONE 'UTC')::int AS h, COUNT(*) AS c
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY h ORDER BY h
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val peakHours = hoursRaw.map { HourCount(hour = (it[0] as Number).toInt(), count = (it[1] as Number).toLong()) }

        @Suppress("UNCHECKED_CAST")
        val daysRaw = em.createNativeQuery("""
            SELECT TRIM(TO_CHAR(starts_at, 'DAY')) AS d, COUNT(*) AS c
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY d ORDER BY c DESC
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any>>

        val peakDays = daysRaw.map { DayCount(day = it[0] as String, count = (it[1] as Number).toLong()) }

        return BookingAnalyticsDto(
            statusBreakdown = statusBreakdown,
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

    fun getMasterAnalytics(from: LocalDate, to: LocalDate): MasterAnalyticsDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        val totalActive = queryLong("SELECT COUNT(*) FROM master_profiles WHERE is_active = true")
        val newInPeriod = queryLong(
            "SELECT COUNT(*) FROM master_profiles WHERE created_at >= ?1 AND created_at < ?2",
            fromInstant, toInstant,
        )

        val avgBookings = queryDoubleOrNull("""
            SELECT AVG(cnt) FROM (
                SELECT COUNT(*) AS cnt FROM bookings
                WHERE created_at >= ?1 AND created_at < ?2
                GROUP BY master_id
            ) sub
        """.trimIndent(), fromInstant, toInstant) ?: 0.0

        @Suppress("UNCHECKED_CAST")
        val topRaw = em.createNativeQuery("""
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
            ORDER BY total DESC
            LIMIT 20
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any?>>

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

    fun getFunnel(from: LocalDate, to: LocalDate): FunnelDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        val funnelEvents = listOf(
            "page_view",
            "master_profile_viewed",
            "booking_started",
            "booking_confirmed",
            "booking_success",
        )

        @Suppress("UNCHECKED_CAST")
        val raw = em.createNativeQuery("""
            SELECT event_name, COUNT(DISTINCT session_id)
            FROM analytics_events
            WHERE event_name IN (?1) AND created_at >= ?2 AND created_at < ?3
            GROUP BY event_name
        """).setParameter(1, funnelEvents).setParameter(2, fromInstant).setParameter(3, toInstant)
            .resultList as List<Array<Any>>

        val counts = raw.associate { it[0] as String to (it[1] as Number).toLong() }
        val ordered = funnelEvents.map { it to (counts[it] ?: 0L) }
        val firstCount = ordered.firstOrNull()?.second?.coerceAtLeast(1) ?: 1L

        val steps = ordered.mapIndexed { index, (name, count) ->
            val prevCount = if (index > 0) ordered[index - 1].second.coerceAtLeast(1) else null
            FunnelStep(
                name = name,
                count = count,
                conversionFromPrevious = prevCount?.let { count.toDouble() / it * 100 },
                conversionFromFirst = count.toDouble() / firstCount * 100,
            )
        }

        return FunnelDto(steps = steps)
    }

    fun getServiceAnalytics(from: LocalDate, to: LocalDate): ServiceAnalyticsDto {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        @Suppress("UNCHECKED_CAST")
        val raw = em.createNativeQuery("""
            SELECT ms.name,
                   COUNT(b.id) AS total,
                   COUNT(b.id) FILTER (WHERE b.status = 'COMPLETED') AS completed,
                   AVG(ms.price_kopecks / 100) AS avg_price,
                   AVG(ms.duration_minutes) AS avg_dur
            FROM master_services ms
            LEFT JOIN bookings b ON b.service_id = ms.id
                AND b.created_at >= ?1 AND b.created_at < ?2
            GROUP BY ms.id, ms.name
            ORDER BY total DESC
            LIMIT 20
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any?>>

        val topServices = raw.map { row ->
            ServiceRankingDto(
                name = row[0] as String,
                totalBookings = (row[1] as Number).toLong(),
                completedBookings = (row[2] as Number).toLong(),
                avgPrice = (row[3] as? Number)?.toInt() ?: 0,
                avgDurationMinutes = (row[4] as? Number)?.toInt() ?: 0,
            )
        }

        val avgPrice = queryDoubleOrNull("""
            SELECT AVG(ms.price_kopecks / 100)
            FROM master_services ms
            JOIN bookings b ON b.service_id = ms.id
            WHERE b.created_at >= ?1 AND b.created_at < ?2
        """.trimIndent(), fromInstant, toInstant)?.toInt() ?: 0

        val avgDuration = queryDoubleOrNull("""
            SELECT AVG(ms.duration_minutes)
            FROM master_services ms
            JOIN bookings b ON b.service_id = ms.id
            WHERE b.created_at >= ?1 AND b.created_at < ?2
        """.trimIndent(), fromInstant, toInstant)?.toInt() ?: 0

        return ServiceAnalyticsDto(
            topServices = topServices,
            avgPrice = avgPrice,
            avgDurationMinutes = avgDuration,
        )
    }

    fun getRealtime(): RealtimeDto {
        val now = Instant.now()
        val fiveMinAgo = now.minusSeconds(300)
        val todayStart = LocalDate.now().atStartOfDay().toInstant(ZoneOffset.UTC)

        val activeUsers = analyticsEventRepository.countDistinctActiveUsers(fiveMinAgo, now)

        val bookingsCreatedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE created_at >= ?1", todayStart,
        )
        val bookingsConfirmedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW') AND updated_at >= ?1", todayStart,
        )
        val bookingsCompletedToday = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED' AND updated_at >= ?1", todayStart,
        )
        val pendingBookings = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE status = 'PENDING'",
        )
        val eventsLast5 = queryLong(
            "SELECT COUNT(*) FROM analytics_events WHERE created_at >= ?1", fiveMinAgo,
        )

        @Suppress("UNCHECKED_CAST")
        val topEventsRaw = em.createNativeQuery("""
            SELECT event_name, COUNT(*) AS c
            FROM analytics_events
            WHERE created_at >= ?1
            GROUP BY event_name ORDER BY c DESC LIMIT 10
        """).setParameter(1, fiveMinAgo)
            .resultList as List<Array<Any>>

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

    private fun getRetentionCohorts(from: LocalDate, to: LocalDate): List<RetentionCohort> {
        val fromInstant = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        val toInstant = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        @Suppress("UNCHECKED_CAST")
        val raw = em.createNativeQuery("""
            WITH cohorts AS (
                SELECT id AS user_id, DATE_TRUNC('week', created_at)::date AS cohort_week
                FROM users
                WHERE created_at >= ?1 AND created_at < ?2
            ),
            activity AS (
                SELECT DISTINCT user_id, DATE_TRUNC('week', created_at)::date AS activity_week
                FROM analytics_events
                WHERE user_id IS NOT NULL AND created_at >= ?1
            )
            SELECT c.cohort_week, COUNT(DISTINCT c.user_id) AS cohort_size,
                   a.activity_week,
                   COUNT(DISTINCT a.user_id) AS active_count
            FROM cohorts c
            LEFT JOIN activity a ON c.user_id = a.user_id
            GROUP BY c.cohort_week, a.activity_week
            ORDER BY c.cohort_week, a.activity_week
        """).setParameter(1, fromInstant).setParameter(2, toInstant)
            .resultList as List<Array<Any?>>

        val grouped = raw.groupBy { (it[0] as LocalDate) }

        return grouped.map { (cohortWeek, rows) ->
            val cohortSize = (rows.first()[1] as Number).toLong()
            val retentionByWeek = rows
                .filter { it[2] != null }
                .map { row ->
                    val activeCount = (row[3] as Number).toLong()
                    if (cohortSize > 0) activeCount.toDouble() / cohortSize * 100 else 0.0
                }
            RetentionCohort(
                cohortWeek = cohortWeek,
                cohortSize = cohortSize,
                retentionByWeek = retentionByWeek,
            )
        }
    }

    private fun queryLong(sql: String, vararg params: Any): Long {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as Number).toLong()
    }

    private fun queryDoubleOrNull(sql: String, vararg params: Any): Double? {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as? Number)?.toDouble()
    }

    private fun delta(current: Long, previous: Long): Double? {
        if (previous == 0L) return null
        return (current - previous).toDouble() / previous * 100
    }
}
