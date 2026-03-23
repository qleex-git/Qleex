package com.qleex.analytics.query

import com.qleex.analytics.dto.ClientSelfStatsDto
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class ClientSelfStatsQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getMyStats(clientId: UUID): ClientSelfStatsDto {
        val totalBookings = queryLong("SELECT COUNT(*) FROM bookings WHERE client_id = ?1", clientId)
        val completedBookings = queryLong("SELECT COUNT(*) FROM bookings WHERE client_id = ?1 AND status = 'COMPLETED'", clientId)
        val totalSpentKopecks = queryLong(
            """SELECT COALESCE(SUM(p.captured_amount_kopecks), 0)
               FROM payments p JOIN bookings b ON p.booking_id = b.id
               WHERE b.client_id = ?1 AND p.status = 'CAPTURED'""".trimIndent(), clientId)
        val uniqueMasters = queryLong("SELECT COUNT(DISTINCT master_id) FROM bookings WHERE client_id = ?1", clientId)
        val reviewsWritten = queryLong("SELECT COUNT(*) FROM reviews WHERE author_id = ?1", clientId)
        val favoriteCount = queryLong("SELECT COUNT(*) FROM favorites WHERE user_id = ?1 AND is_active = true", clientId)
        val memberSinceDays = queryLong(
            "SELECT COALESCE(EXTRACT(DAY FROM NOW() - created_at)::BIGINT, 0) FROM users WHERE id = ?1", clientId)
        val topServiceName = topNStable(
            """SELECT ms.name, COUNT(*) AS cnt
               FROM bookings b JOIN master_services ms ON b.service_id = ms.id
               WHERE b.client_id = ?1 AND b.status = 'COMPLETED'
               GROUP BY ms.name""".trimIndent(),
            orderByMetric = "cnt", tiebreakerId = "ms.name", n = 1, clientId,
        ).firstOrNull()?.let { it[0] as? String }

        return ClientSelfStatsDto(
            totalBookings = totalBookings,
            completedBookings = completedBookings,
            totalSpentKopecks = totalSpentKopecks,
            uniqueMasters = uniqueMasters,
            reviewsWritten = reviewsWritten,
            favoriteCount = favoriteCount,
            memberSinceDays = memberSinceDays.coerceAtLeast(0),
            topServiceName = topServiceName,
        )
    }
}
