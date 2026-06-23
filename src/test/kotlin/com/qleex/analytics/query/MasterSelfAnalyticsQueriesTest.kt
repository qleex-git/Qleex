package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.BookingOutcomeAggregator.BookingOutcome
import com.qleex.bookings.MasterIncomeQueries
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
    private lateinit var incomeQueries: MasterIncomeQueries
    private lateinit var scheduleRepository: com.qleex.masters.repository.MasterScheduleRepository
    private lateinit var queries: MasterSelfAnalyticsQueries

    private val masterId = UUID.randomUUID()
    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        outcomeAggregator = mock()
        incomeQueries = mock()
        scheduleRepository = mock()
        queries = MasterSelfAnalyticsQueries(em, outcomeAggregator, incomeQueries, scheduleRepository)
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
        // Realized income (offline-safe blend) for the period then the comparison period.
        whenever(incomeQueries.incomeKopecks(eq(masterId), any(), any())).thenReturn(100000L, 80000L)
        whenever(incomeQueries.incomeByDay(eq(masterId), any(), any(), any())).thenReturn(emptyList())
        whenever(incomeQueries.retailIncomeKopecks(eq(masterId), any(), any())).thenReturn(7000L)

        // Each createNativeQuery call, in order: #11 material cost, unique clients, repeat rate,
        // avg rating, review count, prev avg rating, booking timeline. (Revenue timeline now comes
        // from incomeQueries.incomeByDay, not a native query.)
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
    fun `getDashboard uses realized income (offline-safe) for GMV`() {
        val outcome = BookingOutcome(0, 0, 10, 0, 0, 0, 0, 0)
        stubAllQueriesForDashboard(outcome, outcome)

        val result = queries.getDashboard(masterId, period)

        verify(incomeQueries, times(2)).incomeKopecks(eq(masterId), any(), any())
        assertEquals(100000L, result.gmvKopecks)
        assertEquals(7000L, result.retailIncomeKopecks) // retail revenue is a separate line from gmv
    }

    @Test
    fun `getDashboard returns null deltas when prior period is zero`() {
        val outcome = BookingOutcome(0, 0, 5, 0, 0, 0, 0, 0)
        val prevOutcome = BookingOutcome.EMPTY

        whenever(outcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome, prevOutcome)
        whenever(incomeQueries.incomeKopecks(eq(masterId), any(), any())).thenReturn(50000L, 0L)
        whenever(incomeQueries.incomeByDay(eq(masterId), any(), any(), any())).thenReturn(emptyList())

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
        )

        val result = queries.getDashboard(masterId, period)

        assertNull(result.deltaBookings)
        assertNull(result.deltaGmvPercent)
    }

    @Test
    fun `getServiceBreakdown returns empty list for master with no services`() {
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyListQuery)
        whenever(incomeQueries.incomeByService(eq(masterId), any(), any())).thenReturn(emptyMap())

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
    fun `getDashboard surfaces material cost and derives margin from income`() {
        val outcome = BookingOutcome(0, 0, 10, 0, 0, 0, 0, 0)
        whenever(outcomeAggregator.aggregate(any(), eq(masterId))).thenReturn(outcome, outcome)
        whenever(incomeQueries.incomeKopecks(eq(masterId), any(), any())).thenReturn(100_000L, 80_000L)
        whenever(incomeQueries.incomeByDay(eq(masterId), any(), any(), any())).thenReturn(emptyList())

        val materialCostQuery = mockScalarQuery(30_000L) // 300 ₽ of materials consumed in the period
        val scalarQuery = mockScalarQuery(5L)
        val nullableScalarQuery = mockScalarQuery(null)
        val emptyListQuery = mockListQuery(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(
            materialCostQuery, // #11 material cost — first native query
            scalarQuery, nullableScalarQuery, nullableScalarQuery, scalarQuery,
            nullableScalarQuery, emptyListQuery,
        )

        val result = queries.getDashboard(masterId, period)

        assertEquals(30_000L, result.materialCostKopecks)
        assertEquals(70_000L, result.marginKopecks) // income 100000 − COGS 30000
    }

    @Test
    fun `getServiceBreakdown attaches per-service income, material cost and margin`() {
        val serviceId = UUID.randomUUID()
        val rowsQuery = mockListQuery(
            // ms.id, ms.name, bookings, completed, cancelled, revenue(stale), avg_rating
            listOf(arrayOf<Any?>(serviceId, "Маникюр", 10L, 8L, 1L, 0L, 4.5)),
        )
        // service_id, SUM(material_cost_kopecks)
        val materialCostQuery = mockListQuery(listOf(arrayOf<Any?>(serviceId, 20_000L)))
        whenever(em.createNativeQuery(any<String>())).thenReturn(rowsQuery, materialCostQuery)
        // Realized income per service replaces the stale payments-only `revenue` column.
        whenever(incomeQueries.incomeByService(eq(masterId), any(), any()))
            .thenReturn(mapOf(serviceId to 50_000L))

        val result = queries.getServiceBreakdown(masterId, period)

        val item = result.services.single()
        assertEquals(50_000L, item.revenueKopecks)
        assertEquals(20_000L, item.materialCostKopecks)
        assertEquals(30_000L, item.marginKopecks) // income 50000 − COGS 20000
    }
}
