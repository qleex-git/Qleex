package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.catalog.EventQualityMetrics
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.SearchAnalyticsDto
import com.qleex.analytics.dto.SearchQueryItem
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class SearchAnalyticsQueries(
    em: EntityManager,
    private val eventQualityMetrics: EventQualityMetrics,
) : AnalyticsQuerySupport(em) {

    fun getSearchAnalytics(period: AnalyticsPeriod): SearchAnalyticsDto {
        val meta = AnalyticsResponseMeta.from(period)
        val quality = eventQualityMetrics.getQuality()

        if (!quality.searchReadiness.ready) {
            return SearchAnalyticsDto(
                meta = meta,
                topQueries = emptyList(),
                noResultQueries = emptyList(),
                totalSearches = 0,
                ready = false,
                readinessDetail = quality.searchReadiness,
            )
        }

        val totalSearches = queryLong(
            """SELECT COUNT(*) FROM analytics_events
               WHERE event_name = 'search_performed' AND created_at >= ?1 AND created_at < ?2""".trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val topQueries = topNStable(
            """SELECT LOWER(TRIM(properties->>'query')) AS q, COUNT(*) AS cnt
               FROM analytics_events
               WHERE event_name = 'search_performed'
                 AND created_at >= ?1 AND created_at < ?2
                 AND TRIM(COALESCE(properties->>'query', '')) != ''
               GROUP BY q""".trimIndent(),
            orderByMetric = "cnt", tiebreakerId = "q",
            n = MetricDefinitions.DEFAULT_TOP_N,
            period.fromInstant, period.toInstant,
        ).map { SearchQueryItem(query = it[0] as String, count = (it[1] as Number).toLong()) }

        val noResultQueries = topNStable(
            """SELECT LOWER(TRIM(properties->>'query')) AS q, COUNT(*) AS cnt
               FROM analytics_events
               WHERE event_name = 'search_performed'
                 AND created_at >= ?1 AND created_at < ?2
                 AND TRIM(COALESCE(properties->>'query', '')) != ''
                 AND (properties->>'resultCount')::INT = 0
               GROUP BY q""".trimIndent(),
            orderByMetric = "cnt", tiebreakerId = "q",
            n = MetricDefinitions.DEFAULT_TOP_N,
            period.fromInstant, period.toInstant,
        ).map { SearchQueryItem(query = it[0] as String, count = (it[1] as Number).toLong()) }

        return SearchAnalyticsDto(
            meta = meta,
            topQueries = topQueries,
            noResultQueries = noResultQueries,
            totalSearches = totalSearches,
            ready = true,
            readinessDetail = quality.searchReadiness,
        )
    }
}
