package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.*
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate

@Component
class ClientInsightsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getClientInsights(period: AnalyticsPeriod): ClientInsightsDto {
        val totalClients = queryLong("SELECT COUNT(*) FROM users WHERE role = 'CLIENT'")
        val newClients = queryLong(
            "SELECT COUNT(*) FROM users WHERE role = 'CLIENT' AND created_at >= ?1 AND created_at < ?2",
            period.fromInstant, period.toInstant,
        )
        val prevNewClients = queryLong(
            "SELECT COUNT(*) FROM users WHERE role = 'CLIENT' AND created_at >= ?1 AND created_at < ?2",
            period.comparisonFromInstant, period.fromInstant,
        )

        val bookingClients = queryLong(
            """
            SELECT COUNT(DISTINCT client_id) FROM bookings
            WHERE created_at >= ?1 AND created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        // Repeat client rate = lifetime
        val clientsWithCompleted = queryLong(
            "SELECT COUNT(DISTINCT client_id) FROM bookings WHERE status = 'COMPLETED'",
        )
        val clientsWithRepeat = queryLong(
            """
            SELECT COUNT(*) FROM (
                SELECT client_id FROM bookings WHERE status = 'COMPLETED'
                GROUP BY client_id HAVING COUNT(*) >= ?1
            ) sub
            """.trimIndent(),
            MetricDefinitions.REPEAT_CLIENT_MIN_BOOKINGS,
        )
        val repeatRate = if (clientsWithCompleted > 0) clientsWithRepeat.toDouble() / clientsWithCompleted * 100 else 0.0

        // Avg bookings per client in period
        val avgBookingsPerClient = queryDoubleOrNull(
            """
            SELECT AVG(cnt) FROM (
                SELECT COUNT(*) AS cnt FROM bookings
                WHERE created_at >= ?1 AND created_at < ?2
                GROUP BY client_id
            ) sub
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        ) ?: 0.0

        // New client registration timeline
        val timelineRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d, COUNT(*) AS c
            FROM users WHERE role = 'CLIENT' AND created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val timeline = zeroFilledTimeline(
            timelineRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        // Client source breakdown (auth provider)
        val sourceRaw = em.nativeQueryRows(
            """
            SELECT uai.provider, COUNT(DISTINCT uai.user_id)
            FROM user_auth_identities uai
            JOIN users u ON u.id = uai.user_id
            WHERE u.role = 'CLIENT' AND u.created_at >= ?1 AND u.created_at < ?2
            GROUP BY uai.provider ORDER BY COUNT(*) DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val clientsBySource = sourceRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        return ClientInsightsDto(
            totalClients = totalClients,
            newClients = newClients,
            deltaNewClients = deltaPercent(newClients, prevNewClients),
            bookingClients = bookingClients,
            repeatClientRate = repeatRate,
            avgBookingsPerClient = avgBookingsPerClient,
            registrationTimeline = timeline,
            clientsBySource = clientsBySource,
        )
    }
}
