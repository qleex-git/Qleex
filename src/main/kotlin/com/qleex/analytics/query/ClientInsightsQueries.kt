package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.ClientInsightsDto
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.LocalDate

@Component
class ClientInsightsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getClientInsights(period: AnalyticsPeriod): ClientInsightsDto {
        // T1.1 — exclude master-created STUB contacts from the registered-client counts (the
        // bookings-based metrics below intentionally KEEP stubs: a stub walk-in is real activity).
        val totalClients = queryLong("SELECT COUNT(*) FROM users WHERE role = 'CLIENT' AND contact_kind <> 'STUB'")
        val newClients = queryLong(
            "SELECT COUNT(*) FROM users WHERE role = 'CLIENT' AND contact_kind <> 'STUB' AND created_at >= ?1 AND created_at < ?2",
            period.fromInstant, period.toInstant,
        )
        val prevNewClients = queryLong(
            "SELECT COUNT(*) FROM users WHERE role = 'CLIENT' AND contact_kind <> 'STUB' AND created_at >= ?1 AND created_at < ?2",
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
            FROM users WHERE role = 'CLIENT' AND contact_kind <> 'STUB' AND created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val timeline = zeroFilledTimeline(
            timelineRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        // Churn: active in comparison period, inactive in current
        val churnedClients: Long? = run {
            val compFrom = period.comparisonFromInstant
            val compTo = period.fromInstant
            queryLong(
                """
                SELECT COUNT(DISTINCT prev.client_id) FROM (
                    SELECT DISTINCT client_id FROM bookings WHERE created_at >= ?1 AND created_at < ?2
                ) prev
                LEFT JOIN (
                    SELECT DISTINCT client_id FROM bookings WHERE created_at >= ?3 AND created_at < ?4
                ) curr ON prev.client_id = curr.client_id
                WHERE curr.client_id IS NULL
                """.trimIndent(),
                compFrom, compTo, period.fromInstant, period.toInstant,
            )
        }

        val activeInPrev = queryLong(
            "SELECT COUNT(DISTINCT client_id) FROM bookings WHERE created_at >= ?1 AND created_at < ?2",
            period.comparisonFromInstant, period.fromInstant,
        )
        val churnRate = safePercent(churnedClients ?: 0L, activeInPrev)

        // Client source breakdown (auth provider)
        val sourceRaw = em.nativeQueryRows(
            """
            SELECT uai.provider, COUNT(DISTINCT uai.user_id)
            FROM user_auth_identities uai
            JOIN users u ON u.id = uai.user_id
            WHERE u.role = 'CLIENT' AND u.contact_kind <> 'STUB' AND u.created_at >= ?1 AND u.created_at < ?2
            GROUP BY uai.provider ORDER BY COUNT(*) DESC
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        val clientsBySource = sourceRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        return ClientInsightsDto(
            meta = AnalyticsResponseMeta.from(period),
            totalClients = totalClients,
            newClients = newClients,
            deltaNewClients = deltaPercent(newClients, prevNewClients),
            bookingClients = bookingClients,
            repeatClientRate = repeatRate,
            avgBookingsPerClient = avgBookingsPerClient,
            churnedClients = churnedClients,
            churnRate = churnRate,
            registrationTimeline = timeline,
            clientsBySource = clientsBySource,
        )
    }
}
