package com.qleex.salons

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.salons.repository.SalonMasterRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

class SalonAnalyticsQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var salonMasterRepository: SalonMasterRepository
    private lateinit var queries: SalonAnalyticsQueries

    private val masterId1 = UUID.fromString("00000000-0000-0000-0000-000000000061")
    private val masterId2 = UUID.fromString("00000000-0000-0000-0000-000000000062")
    private val period = AnalyticsPeriod(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 6, 30))

    @BeforeEach
    fun setUp() {
        em = mock()
        salonMasterRepository = mock()
        queries = SalonAnalyticsQueries(em, salonMasterRepository)
    }

    private fun mockSingleRowQuery(vararg values: Any?): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(listOf(values))
        return query
    }

    private fun mockScalarQuery(result: Any?): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.singleResult).thenReturn(result)
        return query
    }

    private fun mockListQuery(result: List<Array<Any?>>): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(result)
        return query
    }

    @Test
    fun `empty salon returns zeros and empty lists`() {
        val result = queries.getDashboard(emptyList(), 0, period)

        assertEquals(0, result.activeMasterCount)
        assertEquals(0L, result.totalBookings)
        assertEquals(0L, result.completedBookings)
        assertNull(result.completionRate)
        assertEquals(0L, result.noShowCount)
        assertNull(result.deltaBookingsPercent)
        assertNull(result.deltaGmvPercent)
        assertEquals(0L, result.gmvKopecks)
        assertEquals(0L, result.platformFeeKopecks)
        assertEquals(0L, result.uniqueClients)
        assertNull(result.avgRating)
        assertEquals(0L, result.reviewCount)
        assertTrue(result.masters.isEmpty())
        assertEquals(30, result.bookingTimeline.size) // zero-filled for 30 days
        assertEquals(30, result.revenueTimeline.size)
        assertTrue(result.bookingTimeline.all { it.value == 0L })
    }

    @Test
    fun `dashboard aggregates correctly for multi-master salon`() {
        // Query sequence:
        // 1. Booking outcome (current)
        // 2. Booking outcome (comparison)
        // 3. Revenue (current)
        // 4. Revenue (comparison)
        // 5. Unique clients (scalar)
        // 6. Reviews (row)
        // 7. Booking timeline (rows)
        // 8. Revenue timeline (rows)
        // 9. Master breakdown (rows)

        val outcomeQuery = mockSingleRowQuery(50L, 40L, 2L, 3L) // total, completed, cancelled_master, no_show
        val prevOutcomeQuery = mockSingleRowQuery(40L, 30L, 1L, 2L)
        val revenueQuery = mockSingleRowQuery(500000L, 50000L)
        val prevRevenueQuery = mockSingleRowQuery(400000L, 40000L)
        val uniqueClientsQuery = mockScalarQuery(20L)
        val reviewsQuery = mockSingleRowQuery(4.8, 30L)
        val bookingTimelineQuery = mockListQuery(
            listOf(arrayOf<Any?>(Date.valueOf("2025-06-15"), 5L)),
        )
        val revenueTimelineQuery = mockListQuery(
            listOf(arrayOf<Any?>(Date.valueOf("2025-06-15"), 100000L)),
        )
        val masterBreakdownQuery = mockListQuery(
            listOf(
                arrayOf<Any?>(masterId1, "Анна", null, 30L, 25L, 1L, 2L, 300000L, 4.9, 20L, 15L),
                arrayOf<Any?>(masterId2, "Мария", null, 20L, 15L, 1L, 1L, 200000L, 4.6, 10L, 10L),
            ),
        )

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            outcomeQuery,
            prevOutcomeQuery,
            revenueQuery,
            prevRevenueQuery,
            uniqueClientsQuery,
            reviewsQuery,
            bookingTimelineQuery,
            revenueTimelineQuery,
            masterBreakdownQuery,
        )

        val result = queries.getDashboard(listOf(masterId1, masterId2), 2, period)

        assertEquals(2, result.activeMasterCount)
        assertEquals(50L, result.totalBookings)
        assertEquals(40L, result.completedBookings)
        assertEquals(3L, result.noShowCount)
        assertEquals(500000L, result.gmvKopecks)
        assertEquals(50000L, result.platformFeeKopecks)
        assertEquals(20L, result.uniqueClients)
        assertEquals(4.8, result.avgRating)
        assertEquals(30L, result.reviewCount)

        // Deltas
        assertNotNull(result.deltaBookingsPercent) // (50-40)/40 * 100 = 25%
        assertEquals(25.0, result.deltaBookingsPercent)
        assertNotNull(result.deltaGmvPercent) // (500000-400000)/400000 * 100 = 25%
        assertEquals(25.0, result.deltaGmvPercent)

        // Timelines zero-filled
        assertEquals(30, result.bookingTimeline.size)
        assertEquals(30, result.revenueTimeline.size)
        // June 15 should have a value
        val june15Booking = result.bookingTimeline.find { it.date == LocalDate.of(2025, 6, 15) }
        assertNotNull(june15Booking)
        assertEquals(5L, june15Booking?.value)

        // Masters breakdown
        assertEquals(2, result.masters.size)
        assertEquals("Анна", result.masters[0].displayName)
        assertEquals(30L, result.masters[0].totalBookings)
        assertEquals(300000L, result.masters[0].gmvKopecks)
        assertEquals("Мария", result.masters[1].displayName)
        assertEquals(20L, result.masters[1].totalBookings)
    }

    @Test
    fun `completion rate is null when sample is below 10`() {
        // 5 completed + 2 cancelled_by_master + 2 no_show = 9 denominator < 10
        val outcomeQuery = mockSingleRowQuery(12L, 5L, 2L, 2L)
        val prevOutcomeQuery = mockSingleRowQuery(0L, 0L, 0L, 0L)
        val revenueQuery = mockSingleRowQuery(0L, 0L)
        val prevRevenueQuery = mockSingleRowQuery(0L, 0L)
        val uniqueClientsQuery = mockScalarQuery(3L)
        val reviewsQuery = mockSingleRowQuery(null, 0L)
        val bookingTimelineQuery = mockListQuery(emptyList())
        val revenueTimelineQuery = mockListQuery(emptyList())
        val masterBreakdownQuery = mockListQuery(
            listOf(arrayOf<Any?>(masterId1, "Анна", null, 12L, 5L, 2L, 2L, 0L, null, 0L, 3L)),
        )

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            outcomeQuery, prevOutcomeQuery,
            revenueQuery, prevRevenueQuery,
            uniqueClientsQuery, reviewsQuery,
            bookingTimelineQuery, revenueTimelineQuery,
            masterBreakdownQuery,
        )

        val result = queries.getDashboard(listOf(masterId1), 1, period)

        assertNull(result.completionRate)
        assertNull(result.masters[0].completionRate)
    }

    @Test
    fun `reconciliation - aggregate matches sum of master rows`() {
        val outcomeQuery = mockSingleRowQuery(50L, 40L, 2L, 3L)
        val prevOutcomeQuery = mockSingleRowQuery(0L, 0L, 0L, 0L)
        val revenueQuery = mockSingleRowQuery(500000L, 50000L)
        val prevRevenueQuery = mockSingleRowQuery(0L, 0L)
        val uniqueClientsQuery = mockScalarQuery(20L)
        val reviewsQuery = mockSingleRowQuery(4.8, 30L)
        val bookingTimelineQuery = mockListQuery(emptyList())
        val revenueTimelineQuery = mockListQuery(emptyList())
        val masterBreakdownQuery = mockListQuery(
            listOf(
                arrayOf<Any?>(masterId1, "Анна", null, 30L, 25L, 1L, 2L, 300000L, 4.9, 20L, 15L),
                arrayOf<Any?>(masterId2, "Мария", null, 20L, 15L, 1L, 1L, 200000L, 4.6, 10L, 10L),
            ),
        )

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            outcomeQuery, prevOutcomeQuery,
            revenueQuery, prevRevenueQuery,
            uniqueClientsQuery, reviewsQuery,
            bookingTimelineQuery, revenueTimelineQuery,
            masterBreakdownQuery,
        )

        val result = queries.getDashboard(listOf(masterId1, masterId2), 2, period)

        // Reconciliation: aggregate == sum of rows
        assertEquals(result.totalBookings, result.masters.sumOf { it.totalBookings })
        assertEquals(result.gmvKopecks, result.masters.sumOf { it.gmvKopecks })
        assertEquals(result.completedBookings, result.masters.sumOf { it.completedBookings })
        assertEquals(result.reviewCount, result.masters.sumOf { it.reviewCount })
    }

    @Test
    fun `null avg rating when no reviews`() {
        val outcomeQuery = mockSingleRowQuery(10L, 8L, 1L, 1L)
        val prevOutcomeQuery = mockSingleRowQuery(0L, 0L, 0L, 0L)
        val revenueQuery = mockSingleRowQuery(100000L, 10000L)
        val prevRevenueQuery = mockSingleRowQuery(0L, 0L)
        val uniqueClientsQuery = mockScalarQuery(5L)
        val reviewsQuery = mockSingleRowQuery(null, 0L) // no reviews
        val bookingTimelineQuery = mockListQuery(emptyList())
        val revenueTimelineQuery = mockListQuery(emptyList())
        val masterBreakdownQuery = mockListQuery(
            listOf(arrayOf<Any?>(masterId1, "Анна", null, 10L, 8L, 1L, 1L, 100000L, null, 0L, 5L)),
        )

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            outcomeQuery, prevOutcomeQuery,
            revenueQuery, prevRevenueQuery,
            uniqueClientsQuery, reviewsQuery,
            bookingTimelineQuery, revenueTimelineQuery,
            masterBreakdownQuery,
        )

        val result = queries.getDashboard(listOf(masterId1), 1, period)

        assertNull(result.avgRating)
        assertEquals(0L, result.reviewCount)
        assertNull(result.masters[0].avgRating)
    }
}
