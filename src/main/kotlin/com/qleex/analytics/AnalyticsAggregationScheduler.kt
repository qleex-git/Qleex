package com.qleex.analytics

import com.qleex.analytics.entity.DailyStat
import com.qleex.analytics.entity.HourlyBookingStat
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.repository.DailyStatRepository
import com.qleex.analytics.repository.HourlyBookingStatRepository
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Component
class AnalyticsAggregationScheduler(
    private val dailyStatRepository: DailyStatRepository,
    private val hourlyBookingStatRepository: HourlyBookingStatRepository,
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val em: EntityManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 2 * * *")
    fun aggregateYesterday() {
        val yesterday = LocalDate.now().minusDays(1)
        log.info("Aggregating analytics for {}", yesterday)
        aggregateDay(yesterday)
    }

    fun aggregateDay(date: LocalDate) {
        val dayStart = date.atStartOfDay().toInstant(ZoneOffset.UTC)
        val dayEnd = date.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)

        val stat = dailyStatRepository.findByStatDate(date) ?: DailyStat(statDate = date)

        stat.newUsers = queryInt("SELECT COUNT(*) FROM users WHERE created_at >= ?1 AND created_at < ?2", dayStart, dayEnd)
        stat.activeUsers = analyticsEventRepository.countDistinctActiveUsers(dayStart, dayEnd).toInt()

        @Suppress("UNCHECKED_CAST")
        val providerRaw = em.createNativeQuery("""
            SELECT provider, COUNT(DISTINCT user_id) FROM user_auth_identities
            WHERE created_at >= ?1 AND created_at < ?2 GROUP BY provider
        """).setParameter(1, dayStart).setParameter(2, dayEnd)
            .resultList as List<Array<Any>>
        stat.usersByProvider = if (providerRaw.isNotEmpty()) {
            providerRaw.joinToString(",", "{", "}") { "\"${it[0]}\":${(it[1] as Number).toLong()}" }
        } else null

        stat.bookingsCreated = queryInt("SELECT COUNT(*) FROM bookings WHERE created_at >= ?1 AND created_at < ?2", dayStart, dayEnd)
        stat.bookingsConfirmed = queryInt("SELECT COUNT(*) FROM bookings WHERE status IN ('CONFIRMED','COMPLETED','NO_SHOW') AND updated_at >= ?1 AND updated_at < ?2", dayStart, dayEnd)
        stat.bookingsCompleted = queryInt("SELECT COUNT(*) FROM bookings WHERE status = 'COMPLETED' AND updated_at >= ?1 AND updated_at < ?2", dayStart, dayEnd)
        stat.bookingsCancelled = queryInt("SELECT COUNT(*) FROM bookings WHERE status = 'CANCELLED' AND updated_at >= ?1 AND updated_at < ?2", dayStart, dayEnd)
        stat.bookingsNoShow = queryInt("SELECT COUNT(*) FROM bookings WHERE status = 'NO_SHOW' AND updated_at >= ?1 AND updated_at < ?2", dayStart, dayEnd)

        stat.avgLeadTimeMinutes = queryDoubleOrNull("""
            SELECT AVG(EXTRACT(EPOCH FROM (starts_at - created_at)) / 60)
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
        """.trimIndent(), dayStart, dayEnd)

        stat.avgConfirmMinutes = queryDoubleOrNull("""
            SELECT AVG(EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
            FROM bookings
            WHERE status IN ('CONFIRMED','COMPLETED','NO_SHOW')
              AND created_at >= ?1 AND created_at < ?2
        """.trimIndent(), dayStart, dayEnd)

        stat.activeMasters = queryInt("SELECT COUNT(*) FROM master_profiles WHERE is_active = true AND created_at < ?1", dayEnd)
        stat.newMasters = queryInt("SELECT COUNT(*) FROM master_profiles WHERE created_at >= ?1 AND created_at < ?2", dayStart, dayEnd)

        stat.funnelPageView = countEvent("page_view", dayStart, dayEnd)
        stat.funnelMasterViewed = countEvent("master_profile_viewed", dayStart, dayEnd)
        stat.funnelBookingStarted = countEvent("booking_started", dayStart, dayEnd)
        stat.funnelBookingConfirmed = countEvent("booking_confirmed", dayStart, dayEnd)
        stat.funnelBookingSuccess = countEvent("booking_success", dayStart, dayEnd)

        stat.webSessions = analyticsEventRepository.countDistinctSessionsByPlatform("web", dayStart, dayEnd).toInt()
        stat.telegramSessions = analyticsEventRepository.countDistinctSessionsByPlatform("telegram", dayStart, dayEnd).toInt()

        dailyStatRepository.save(stat)

        // Hourly booking stats
        @Suppress("UNCHECKED_CAST")
        val hourlyRaw = em.createNativeQuery("""
            SELECT EXTRACT(HOUR FROM created_at AT TIME ZONE 'UTC')::int AS h, COUNT(*)
            FROM bookings WHERE created_at >= ?1 AND created_at < ?2
            GROUP BY h
        """).setParameter(1, dayStart).setParameter(2, dayEnd)
            .resultList as List<Array<Any>>

        hourlyRaw.forEach { row ->
            val hour = (row[0] as Number).toInt()
            val count = (row[1] as Number).toInt()
            val hStat = hourlyBookingStatRepository.findByStatDateAndHourOfDay(date, hour)
                ?: HourlyBookingStat(statDate = date, hourOfDay = hour)
            hStat.bookingsCreated = count
            hourlyBookingStatRepository.save(hStat)
        }

        log.info("Aggregation complete for {}", date)
    }

    private fun countEvent(eventName: String, from: Instant, to: Instant): Int =
        analyticsEventRepository.countByEventNameAndPeriod(eventName, from, to).toInt()

    private fun queryInt(sql: String, vararg params: Any): Int {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as Number).toInt()
    }

    private fun queryDoubleOrNull(sql: String, vararg params: Any): Double? {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as? Number)?.toDouble()
    }
}
