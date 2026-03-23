package com.qleex.analytics.catalog

import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Per-event and per-category quality metrics for analytics event stream.
 * Used to gate downstream consumers (e.g., search analytics dashboard).
 */
@Component
class EventQualityMetrics(private val em: EntityManager) {

    fun getQuality(): EventQualityDto {
        val lookbackStart = Instant.now().minus(Duration.ofDays(7))

        val eventCounts = queryEventCounts(lookbackStart)
        val totalEvents = eventCounts.values.sum()

        val unknownCount = eventCounts.filterKeys { it !in EventCatalog.allNames }.values.sum()
        val globalUnknownRate = safeRate(unknownCount, totalEvents)

        val perEvent = EventCatalog.ALL.values.map { def ->
            val count = eventCounts[def.name] ?: 0
            EventQualityItem(
                name = def.name,
                version = def.version,
                category = def.category.name,
                lifecycle = def.lifecycle.name,
                observedCount = count,
                missingPropCount = 0, // TODO: requires JSONB prop inspection, deferred
                missingPropRate = 0.0,
            )
        }

        val perCategory = EventCatalog.EventCategory.entries.map { cat ->
            val defsInCategory = EventCatalog.ALL.values.filter { it.category == cat }
            val observedInCategory = defsInCategory.count { (eventCounts[it.name] ?: 0) > 0 }

            CategoryQuality(
                category = cat.name,
                defined = defsInCategory.size,
                observed = observedInCategory,
                coverageRate = safeRate(observedInCategory.toLong(), defsInCategory.size.toLong()),
                missingPropRate = 0.0, // deferred until JSONB inspection
            )
        }

        val searchReady = isSearchReady(perEvent)

        return EventQualityDto(
            totalEvents = totalEvents,
            globalUnknownRate = globalUnknownRate,
            perEvent = perEvent,
            perCategory = perCategory,
            searchReadiness = searchReady,
        )
    }

    private fun isSearchReady(perEvent: List<EventQualityItem>): SearchReadiness {
        val requiredEvents = listOf("search_performed", "search_result_clicked", "search_no_results")
        val searchItems = perEvent.filter { it.name in requiredEvents }
        val allPresent = searchItems.all { it.observedCount > 0 }
        val maxMissingPropRate = searchItems.maxOfOrNull { it.missingPropRate } ?: 0.0

        return SearchReadiness(
            ready = allPresent && maxMissingPropRate < 10.0,
            requiredEventsPresent = allPresent,
            maxMissingPropRate = maxMissingPropRate,
            searchCategoryCoverage = EventCatalog.ALL.values
                .count { it.category == EventCatalog.EventCategory.SEARCH }
                .let { defined -> if (defined > 0) searchItems.count { it.observedCount > 0 }.toDouble() / defined * 100 else 0.0 },
        )
    }

    private fun queryEventCounts(since: Instant): Map<String, Long> {
        val rows = em.nativeQueryRows(
            "SELECT event_name, COUNT(*) FROM analytics_events WHERE created_at >= ?1 GROUP BY event_name",
            since,
        )
        return rows.associate { (it[0] as String) to (it[1] as Number).toLong() }
    }

    private fun safeRate(numerator: Long, denominator: Long): Double =
        if (denominator == 0L) 0.0 else numerator.toDouble() / denominator * 100
}
