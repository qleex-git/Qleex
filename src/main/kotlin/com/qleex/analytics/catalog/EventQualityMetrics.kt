package com.qleex.analytics.catalog

import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * Per-event and per-category quality metrics for analytics event stream.
 * Used to gate downstream consumers (e.g., search analytics dashboard).
 */
@Component
class EventQualityMetrics(private val em: EntityManager) {

    private val log = LoggerFactory.getLogger(EventQualityMetrics::class.java)

    fun getQuality(): EventQualityDto {
        val lookbackStart = Instant.now().minus(Duration.ofDays(7))

        val eventCounts = queryEventCounts(lookbackStart)
        val totalEvents = eventCounts.values.sum()

        val unknownCount = eventCounts.filterKeys { it !in EventCatalog.allNames }.values.sum()
        val globalUnknownRate = safeRate(unknownCount, totalEvents)

        // W12.E #3: per-(name, version) missing-prop count, computed via
        // JSONB key-existence operator. See [queryMissingPropCount] for the
        // SQL contract.
        val missingByEvent: Map<Pair<String, Int>, Long> = EventCatalog.ALL.values
            .filter { it.requiredProps.isNotEmpty() }
            .associate { def ->
                (def.name to def.version) to queryMissingPropCount(def, lookbackStart)
            }

        val perEvent = EventCatalog.ALL.values.map { def ->
            val count = eventCounts[def.name] ?: 0
            val missing = missingByEvent[def.name to def.version] ?: 0L
            EventQualityItem(
                name = def.name,
                version = def.version,
                category = def.category.name,
                lifecycle = def.lifecycle.name,
                observedCount = count,
                missingPropCount = missing,
                missingPropRate = safeRate(missing, count),
            )
        }

        val perCategory = EventCatalog.EventCategory.entries.map { cat ->
            val defsInCategory = EventCatalog.ALL.values.filter { it.category == cat }
            val observedInCategory = defsInCategory.count { (eventCounts[it.name] ?: 0) > 0 }
            val itemsInCategory = perEvent.filter { it.category == cat.name }
            val maxMissingRate = itemsInCategory.maxOfOrNull { it.missingPropRate } ?: 0.0

            CategoryQuality(
                category = cat.name,
                defined = defsInCategory.size,
                observed = observedInCategory,
                coverageRate = safeRate(observedInCategory.toLong(), defsInCategory.size.toLong()),
                missingPropRate = maxMissingRate,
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

    /**
     * W12.E #3: count rows for `(event_name, event_version)` whose JSONB
     * `properties` is missing at least one of the catalog-declared required
     * keys. Uses PostgreSQL's `?&` JSONB "all keys exist" operator —
     * negation gives "at least one missing". The `?&` token must be escaped
     * as `??&` inside JPA native SQL because Hibernate parses a single `?`
     * as a positional bind placeholder.
     *
     * Required-key strings are inlined into the array literal (`ARRAY['k1',
     * 'k2']`) instead of bound — they originate from compile-time constants
     * in [EventCatalog], not user input. We still defensively reject any
     * key that doesn't match `^[A-Za-z_][A-Za-z0-9_]*$` so a future catalog
     * typo can't slip past as a SQL injection vector.
     */
    private fun queryMissingPropCount(def: EventCatalog.EventDefinition, since: Instant): Long {
        val safeKeyPattern = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
        val unsafe = def.requiredProps.filterNot { safeKeyPattern.matches(it) }
        if (unsafe.isNotEmpty()) {
            log.error(
                "EventCatalog has unsafe required-prop keys (skipping JSONB check): event={}, version={}, unsafe={}",
                def.name, def.version, unsafe,
            )
            return 0L
        }
        val keysLiteral = def.requiredProps.joinToString(",", prefix = "ARRAY[", postfix = "]::text[]") { "'$it'" }
        val sql = """
            SELECT COUNT(*) FROM analytics_events
            WHERE event_name = ?1 AND event_version = ?2 AND created_at >= ?3
              AND (properties IS NULL OR NOT (properties ??& $keysLiteral))
        """.trimIndent()
        val result = em.createNativeQuery(sql)
            .setParameter(1, def.name)
            .setParameter(2, def.version)
            .setParameter(3, since)
            .singleResult as Number
        return result.toLong()
    }

    private fun safeRate(numerator: Long, denominator: Long): Double =
        if (denominator == 0L) 0.0 else numerator.toDouble() / denominator * 100
}
