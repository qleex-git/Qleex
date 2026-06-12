package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class BookingFunnelQueriesTest {

    private val em: EntityManager = mock()
    private val queries = BookingFunnelQueries(em)

    private fun scalar(v: Long): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.singleResult).thenReturn(v)
        return q
    }

    @Test
    fun `builds ordered funnel with conversions`() {
        val s = listOf(scalar(100), scalar(80), scalar(60), scalar(50), scalar(40))
        whenever(em.createNativeQuery(any<String>())).thenReturn(s[0], s[1], s[2], s[3], s[4])

        val dto = queries.getFunnel(AnalyticsPeriod.lastNDays(30))

        assertEquals(5, dto.steps.size)
        assertEquals(100, dto.steps[0].count)
        assertNull(dto.steps[0].conversionFromPrevious)
        assertEquals(80.0, dto.steps[1].conversionFromPrevious)
        assertEquals(40.0, dto.steps[4].conversionFromFirst)
    }
}
