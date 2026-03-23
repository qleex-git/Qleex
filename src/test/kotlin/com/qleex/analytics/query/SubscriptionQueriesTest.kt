package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*
import org.mockito.kotlin.*
import java.time.LocalDate

class SubscriptionQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: SubscriptionQueries

    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = SubscriptionQueries(em)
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

    @Test
    fun `returns plan distribution`() {
        val planRows = listOf(
            arrayOf<Any>("FREE" as Any, 50L as Any),
            arrayOf<Any>("PREMIUM" as Any, 10L as Any),
        )
        val planQuery = mockListQuery(planRows)
        val commissionQuery = mockScalarQuery(100000L)
        val avgQuery = mockListQuery(listOf(
            arrayOf<Any?>("FREE", 5000L),
            arrayOf<Any?>("PREMIUM", 15000L),
        ))

        whenever(em.createNativeQuery(any<String>())).thenReturn(planQuery, commissionQuery, avgQuery)

        val result = queries.getSubscriptionAnalytics(period)

        assertEquals(50L, result.planDistribution["FREE"])
        assertEquals(10L, result.planDistribution["PREMIUM"])
    }

    @Test
    fun `returns commission revenue`() {
        val planQuery = mockListQuery(listOf(arrayOf<Any>("FREE" as Any, 30L as Any)))
        val commissionQuery = mockScalarQuery(250000L)
        val avgQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(planQuery, commissionQuery, avgQuery)

        val result = queries.getSubscriptionAnalytics(period)

        assertEquals(250000L, result.commissionRevenueKopecks)
    }

    @Test
    fun `empty period returns zero`() {
        val emptyPlanQuery = mockListQuery(emptyList())
        val zeroCommissionQuery = mockScalarQuery(0L)
        val emptyAvgQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyPlanQuery, zeroCommissionQuery, emptyAvgQuery)

        val result = queries.getSubscriptionAnalytics(period)

        assertTrue(result.planDistribution.isEmpty())
        assertEquals(0L, result.commissionRevenueKopecks)
        assertTrue(result.avgRevenuePerPlanKopecks.isEmpty())
    }
}
