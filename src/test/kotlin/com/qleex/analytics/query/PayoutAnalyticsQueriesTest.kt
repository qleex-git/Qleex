package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.util.UUID

class PayoutAnalyticsQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: PayoutAnalyticsQueries
    private val period = AnalyticsPeriod.lastNDays(30)
    private val masterId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = PayoutAnalyticsQueries(em)
    }

    private fun scalar(result: Any?): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.singleResult).thenReturn(result)
        return q
    }

    @Test
    fun `no payout rows yields real zero`() {
        val zero = scalar(0L)
        whenever(em.createNativeQuery(any<String>())).thenReturn(zero)
        assertEquals(0L, queries.paidOutKopecks(period))
        assertEquals(0L, queries.pendingPayoutKopecks())
        assertEquals(0L, queries.paidOutKopecksForMaster(masterId, period))
        assertEquals(0L, queries.pendingPayoutKopecksForMaster(masterId))
    }

    @Test
    fun `pending and paid passthrough`() {
        val paid = scalar(0L)
        val pending = scalar(880_000L)
        whenever(em.createNativeQuery(any<String>())).thenReturn(paid, pending)
        assertEquals(0L, queries.paidOutKopecks(period))
        assertEquals(880_000L, queries.pendingPayoutKopecks())
    }
}
