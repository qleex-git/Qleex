package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.util.UUID

class BookingRevenueQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: BookingRevenueQueries
    private val period = AnalyticsPeriod.lastNDays(30)
    private val masterId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = BookingRevenueQueries(em)
    }

    private fun scalar(result: Any?): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.singleResult).thenReturn(result)
        return q
    }

    @Test
    fun `empty period returns real zero, not null`() {
        val zero = scalar(0L)
        whenever(em.createNativeQuery(any<String>())).thenReturn(zero)
        assertEquals(0L, queries.grossKopecks(period))
        assertEquals(0L, queries.discountsKopecks(period))
        assertEquals(0L, queries.giftCardsKopecks(period))
        assertEquals(0L, queries.noShowLostGrossKopecks(period))
        assertEquals(0L, queries.noShowCount(period))
        assertEquals(0L, queries.bookedPipelineKopecks())
        assertEquals(0L, queries.grossKopecksForMaster(masterId, period))
    }

    @Test
    fun `gross passthrough`() {
        val q = scalar(750_000L)
        whenever(em.createNativeQuery(any<String>())).thenReturn(q)
        assertEquals(750_000L, queries.grossKopecks(period))
    }

    @Test
    fun `grossByDay maps rows to date-value pairs`() {
        val day = java.time.LocalDate.of(2026, 1, 5)
        val listQuery = mock<Query>()
        whenever(listQuery.setParameter(any<Int>(), any())).thenReturn(listQuery)
        whenever(listQuery.resultList).thenReturn(listOf(arrayOf<Any?>(day, 12_300L)))
        whenever(em.createNativeQuery(any<String>())).thenReturn(listQuery)

        val result = queries.grossByDay(period)

        assertEquals(1, result.size)
        assertEquals(day to 12_300L, result[0])
    }
}
