package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.BookingOutcomeAggregator.BookingOutcome
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDate
import java.util.UUID

class MasterSelfAnalyticsQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var outcomeAggregator: BookingOutcomeAggregator
    private lateinit var moneyAggregation: MoneyAggregation
    private lateinit var queries: MasterSelfAnalyticsQueries

    private val masterId = UUID.randomUUID()
    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        outcomeAggregator = mock()
        moneyAggregation = mock()
        queries = MasterSelfAnalyticsQueries(em, outcomeAggregator, moneyAggregation)
    }

    private fun mockScalarQuery(result: Any?): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.singleResult).thenReturn(result)
        return query
    }

    private fun mockListQuery(result: List<Any>): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(result)
        return query
    }

    private fun stubAllQueriesForDashboard(outcome: BookingOutcome, prevOutcome: BookingOutcome) {
        whenever(outcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome, prevOutcome)
        whenever(moneyAggregation.gmvKopecksForMaster(eq(masterId), any())).thenReturn(100000L, 80000L)

        // Each createNativeQuery call, in order: #11 material cost, unique clients, repeat rate,
        // avg rating, review count, prev avg rating, booking timeline, revenue timeline
        val scalarQuery = mockScalarQuery(5L)
        val nullableScalarQuery = mockScalarQuery(null)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            scalarQuery,       // #11 material cost (COGS) — first native query
            scalarQuery,       // unique clients
            nullableScalarQuery, // repeat rate
            nullableScalarQuery, // avg rating
            scalarQuery,       // review count
            nullableScalarQuery, // prev avg rating
            emptyListQuery,    // booking timeline
            emptyListQuery,    // revenue timeline
        )
    }

    @Test
    fun `getDashboard uses BookingOutcomeAggregator with master filter`() {
        val outcome = BookingOutcome(0, 5, 20, 2, 1, 0, 0, 0)
        val prevOutcome = BookingOutcome(0, 3, 15, 1, 0, 0, 0, 0)
        stubAllQueriesForDashboard(outcome, prevOutcome)

        val result = queries.getDashboard(masterId, period)

        verify(outcomeAggregator, times(2)).aggregate(any(), eq(masterId))
        assertEquals(28L, result.totalBookings)
        assertEquals(20L, result.completedBookings)
    }

    @Test
    fun `getDashboard uses MoneyAggregation for GMV`() {
        val outcome = BookingOutcome(0, 0, 10, 0, 0, 0, 0, 0)
        stubAllQueriesForDashboard(outcome, outcome)

        val result = queries.getDashboard(masterId, period)

        verify(moneyAggregation, times(2)).gmvKopecksForMaster(eq(masterId), any())
        assertEquals(100000L, result.gmvKopecks)
    }

    @Test
    fun `getDashboard returns null deltas when prior period is zero`() {
        val outcome = BookingOutcome(0, 0, 5, 0, 0, 0, 0, 0)
        val prevOutcome = BookingOutcome.EMPTY

        whenever(outcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome, prevOutcome)
        whenever(moneyAggregation.gmvKopecksForMaster(eq(masterId), any())).thenReturn(50000L, 0L)

        val scalarQuery = mockScalarQuery(3L)
        val nullableScalarQuery = mockScalarQuery(null)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            scalarQuery,       // #11 material cost (COGS) — first native query
            scalarQuery,
            nullableScalarQuery,
            nullableScalarQuery,
            scalarQuery,
            nullableScalarQuery,
            emptyListQuery,
            emptyListQuery,
        )

        val result = queries.getDashboard(masterId, period)

        assertNull(result.deltaBookings)
        assertNull(result.deltaGmvPercent)
    }

    @Test
    fun `getServiceBreakdown returns empty list for master with no services`() {
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyListQuery)

        val result = queries.getServiceBreakdown(masterId, period)

        assertTrue(result.services.isEmpty())
    }

    @Test
    fun `getPeakTimes returns empty hours for master with no bookings`() {
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyListQuery, emptyListQuery)

        val result = queries.getPeakTimes(masterId, period)

        assertTrue(result.peakHours.isEmpty())
        assertTrue(result.peakDays.isEmpty())
    }

    @Test
    fun `getDashboard returns null completion rate when outcome has null rate`() {
        // fewer than COMPLETION_RATE_MIN_SAMPLE bookings → completionRate = null
        val outcome = BookingOutcome(0, 0, 3, 0, 0, 0, 0, 0) // total relevant < 10
        val prevOutcome = BookingOutcome(0, 0, 2, 0, 0, 0, 0, 0)
        stubAllQueriesForDashboard(outcome, prevOutcome)

        val result = queries.getDashboard(masterId, period)

        assertNull(result.completionRate)
        assertNull(result.deltaCompletionRate)
    }

    @Test
    fun `getDashboard surfaces material cost and derives margin from gmv`() {
        val outcome = BookingOutcome(0, 0, 10, 0, 0, 0, 0, 0)
        whenever(outcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome, outcome)
        whenever(moneyAggregation.gmvKopecksForMaster(eq(masterId), any())).thenReturn(100_000L, 80_000L)

        val materialCostQuery = mockScalarQuery(30_000L) // 300 ₽ of materials consumed in the period
        val scalarQuery = mockScalarQuery(5L)
        val nullableScalarQuery = mockScalarQuery(null)
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(
            materialCostQuery, // #11 material cost — first native query
            scalarQuery, nullableScalarQuery, nullableScalarQuery, scalarQuery,
            nullableScalarQuery, emptyListQuery, emptyListQuery,
        )

        val result = queries.getDashboard(masterId, period)

        assertEquals(30_000L, result.materialCostKopecks)
        assertEquals(70_000L, result.marginKopecks) // gmv 100000 − COGS 30000
    }

    @Test
    fun `getServiceBreakdown attaches per-service material cost and margin`() {
        val serviceId = UUID.randomUUID()
        val rowsQuery = mockListQuery(
            // ms.id, ms.name, bookings, completed, cancelled, revenue, avg_rating
            listOf(arrayOf<Any?>(serviceId, "Маникюр", 10L, 8L, 1L, 50_000L, 4.5)),
        )
        // service_id, SUM(material_cost_kopecks)
        val materialCostQuery = mockListQuery(listOf(arrayOf<Any?>(serviceId, 20_000L)))
        whenever(em.createNativeQuery(any<String>())).thenReturn(rowsQuery, materialCostQuery)

        val result = queries.getServiceBreakdown(masterId, period)

        val item = result.services.single()
        assertEquals(20_000L, item.materialCostKopecks)
        assertEquals(30_000L, item.marginKopecks) // revenue 50000 − COGS 20000
    }
}
