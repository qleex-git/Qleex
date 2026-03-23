package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.FunnelDto
import com.qleex.analytics.dto.FunnelStep
import com.qleex.analytics.nativeQueryRowsWithParams
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class FunnelQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    private val funnelEvents = listOf(
        "page_view",
        "master_profile_viewed",
        "booking_started",
        "booking_confirmed",
        "booking_success",
    )

    fun getFunnel(period: AnalyticsPeriod): FunnelDto {
        val raw = em.nativeQueryRowsWithParams(
            """
            SELECT event_name, COUNT(DISTINCT session_id)
            FROM analytics_events
            WHERE event_name IN (?1) AND created_at >= ?2 AND created_at < ?3
            GROUP BY event_name
            """.trimIndent(),
            mapOf(1 to funnelEvents, 2 to period.fromInstant, 3 to period.toInstant),
        )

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

        return FunnelDto(meta = AnalyticsResponseMeta.from(period), steps = steps)
    }
}
