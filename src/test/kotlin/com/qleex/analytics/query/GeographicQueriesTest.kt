package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.mockito.kotlin.*
import java.time.LocalDate

class GeographicQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: GeographicQueries

    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = GeographicQueries(em)
    }

    private fun mockListQuery(result: List<Any?>): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(result)
        return query
    }

    @Test
    fun `returns empty cities for empty period`() {
        val emptyQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyQuery, emptyQuery)

        val result = queries.getGeographicAnalytics(period)

        assertTrue(result.cities.isEmpty())
        assertEquals(period.from, result.meta.periodFrom)
        assertEquals(period.to, result.meta.periodTo)
    }

    @Test
    fun `normalizes city names (trim, lower, null default)`() {
        val currentRows = listOf(
            arrayOf<Any?>("екатеринбург", 10L, 50000L, 3L),
            arrayOf<Any?>("не указан", 2L, 0L, 1L),
        )
        val prevRows = listOf(
            arrayOf<Any?>("екатеринбург", 8L),
        )

        val currentQuery = mockListQuery(currentRows)
        val prevQuery = mockListQuery(prevRows)
        whenever(em.createNativeQuery(any<String>())).thenReturn(currentQuery, prevQuery)

        val result = queries.getGeographicAnalytics(period)

        assertEquals(2, result.cities.size)
        assertEquals("екатеринбург", result.cities[0].city)
        assertEquals(10L, result.cities[0].bookings)
        assertEquals(50000L, result.cities[0].revenueKopecks)
        assertEquals(3L, result.cities[0].masters)
        assertEquals("не указан", result.cities[1].city)
    }

    @Test
    fun `growth percent null when no prior data`() {
        val currentRows = listOf(
            arrayOf<Any?>("москва", 5L, 20000L, 2L),
        )
        val prevRows = emptyList<Any?>()

        val currentQuery = mockListQuery(currentRows)
        val prevQuery = mockListQuery(prevRows)
        whenever(em.createNativeQuery(any<String>())).thenReturn(currentQuery, prevQuery)

        val result = queries.getGeographicAnalytics(period)

        assertEquals(1, result.cities.size)
        assertNull(result.cities[0].growthPercent) // no prior data → deltaPercent returns null
    }
}
