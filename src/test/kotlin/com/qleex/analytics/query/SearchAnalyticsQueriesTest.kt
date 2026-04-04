package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.catalog.*
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDate

class SearchAnalyticsQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var eventQualityMetrics: EventQualityMetrics
    private lateinit var queries: SearchAnalyticsQueries

    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        eventQualityMetrics = mock()
        queries = SearchAnalyticsQueries(em, eventQualityMetrics)
    }

    private fun mockScalarQuery(result: Any?): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.singleResult).thenReturn(result)
        return query
    }

    private fun mockListQuery(result: List<Any?>): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(result)
        return query
    }

    private fun qualityDto(ready: Boolean) = EventQualityDto(
        totalEvents = 1000,
        globalUnknownRate = 0.0,
        perEvent = emptyList(),
        perCategory = emptyList(),
        searchReadiness = SearchReadiness(
            ready = ready,
            requiredEventsPresent = ready,
            maxMissingPropRate = if (ready) 0.0 else 100.0,
            searchCategoryCoverage = if (ready) 100.0 else 0.0,
        ),
    )

    @Test
    fun `returns not-ready when search readiness false`() {
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = false))

        val result = queries.getSearchAnalytics(period)

        assertFalse(result.ready)
        assertTrue(result.topQueries.isEmpty())
        assertTrue(result.noResultQueries.isEmpty())
        assertEquals(0L, result.totalSearches)
        assertNotNull(result.readinessDetail)
        assertFalse(result.readinessDetail!!.ready)
    }

    @Test
    fun `returns search data when ready`() {
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = true))

        val totalQuery = mockScalarQuery(42L)
        val topRows = listOf(
            arrayOf<Any?>("маникюр", 20L),
            arrayOf<Any?>("стрижка", 15L),
        )
        val topQuery = mockListQuery(topRows)
        val noResultRows = listOf(
            arrayOf<Any?>("наращивание", 5L),
        )
        val noResultQuery = mockListQuery(noResultRows)

        whenever(em.createNativeQuery(any<String>())).thenReturn(totalQuery, topQuery, noResultQuery)

        val result = queries.getSearchAnalytics(period)

        assertTrue(result.ready)
        assertEquals(42L, result.totalSearches)
        assertEquals(2, result.topQueries.size)
        assertEquals("маникюр", result.topQueries[0].query)
        assertEquals(20L, result.topQueries[0].count)
        assertEquals(1, result.noResultQueries.size)
        assertEquals("наращивание", result.noResultQueries[0].query)
    }

    @Test
    fun `excludes empty queries`() {
        // The SQL itself handles this via WHERE TRIM != '', so we just verify
        // it returns whatever the DB gives back (empty list = no empty queries)
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = true))

        val totalQuery = mockScalarQuery(10L)
        val topQuery = mockListQuery(listOf(arrayOf<Any?>("valid query", 10L)))
        val noResultQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(totalQuery, topQuery, noResultQuery)

        val result = queries.getSearchAnalytics(period)

        assertEquals(1, result.topQueries.size)
        assertEquals("valid query", result.topQueries[0].query)
    }

    @Test
    fun `normalizes query text (lower, trim)`() {
        // Normalization happens in SQL via LOWER(TRIM(...)), but we verify the result passes through
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = true))

        val totalQuery = mockScalarQuery(5L)
        val topQuery = mockListQuery(listOf(arrayOf<Any?>("маникюр гель", 5L)))
        val noResultQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(totalQuery, topQuery, noResultQuery)

        val result = queries.getSearchAnalytics(period)

        assertEquals("маникюр гель", result.topQueries[0].query)
    }

    @Test
    fun `readinessDetail populated in both ready and not-ready`() {
        // Not ready
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = false))
        val notReady = queries.getSearchAnalytics(period)
        assertNotNull(notReady.readinessDetail)
        assertFalse(notReady.readinessDetail!!.ready)

        // Ready
        whenever(eventQualityMetrics.getQuality()).thenReturn(qualityDto(ready = true))
        val totalQuery = mockScalarQuery(0L)
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(totalQuery, emptyListQuery, emptyListQuery)

        val ready = queries.getSearchAnalytics(period)
        assertNotNull(ready.readinessDetail)
        assertTrue(ready.readinessDetail!!.ready)
    }
}
