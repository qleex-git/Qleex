package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDate
import java.time.ZoneOffset

class CohortQueriesTest {

    private val em: EntityManager = mock()
    private val queries = CohortQueries(em)

    private fun rows(result: List<Array<Any>>): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.resultList).thenReturn(result)
        return q
    }

    @Test
    fun `empty when no clients`() {
        val empty = rows(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(empty)
        val dto = queries.getRetention(AnalyticsPeriod.lastNDays(30))
        assertTrue(dto.cohorts.isEmpty())
        assertEquals(5, dto.maxOffset)
    }

    @Test
    fun `computes retention pct for current-month cohort`() {
        val month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).toString().substring(0, 7) // YYYY-MM
        val sizes = rows(listOf(arrayOf<Any>(month, 10L)))
        val active = rows(listOf(arrayOf<Any>(month, 0L, 4L))) // offset 0, 4 active
        whenever(em.createNativeQuery(any<String>())).thenReturn(sizes, active)

        val dto = queries.getRetention(AnalyticsPeriod.lastNDays(30))

        assertEquals(1, dto.cohorts.size)
        val row = dto.cohorts.first()
        assertEquals(month, row.cohortMonth)
        assertEquals(10L, row.size)
        assertEquals(40.0, row.retention[0])
    }
}
