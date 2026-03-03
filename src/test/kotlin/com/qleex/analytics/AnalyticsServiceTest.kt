package com.qleex.analytics

import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.repository.DailyStatRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDate

class AnalyticsServiceTest {

    private val em: EntityManager = mock()
    private val analyticsEventRepository: AnalyticsEventRepository = mock()
    private val dailyStatRepository: DailyStatRepository = mock()

    private lateinit var service: AnalyticsService

    @BeforeEach
    fun setUp() {
        service = AnalyticsService(em, analyticsEventRepository, dailyStatRepository)

        // Default mock: all native queries return 0 for scalars, empty for lists
        val mockQuery = mock<Query> {
            on { setParameter(any<Int>(), anyOrNull()) } doReturn it
            on { singleResult } doReturn 0L
            on { resultList } doReturn emptyList<Any>()
        }
        whenever(em.createNativeQuery(any<String>())).thenReturn(mockQuery)
        whenever(analyticsEventRepository.countDistinctActiveUsers(any(), any())).thenReturn(0)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(any(), any(), any())).thenReturn(0)
        whenever(analyticsEventRepository.countDistinctSessionsByPlatform(any(), any(), any())).thenReturn(0)
    }

    @Test
    fun `getOverview returns OverviewDto with zero values when no data`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)

        val result = service.getOverview(from, to)

        assertEquals(0L, result.totalUsers)
        assertEquals(0L, result.newUsersInPeriod)
        assertEquals(0L, result.totalBookings)
        assertEquals(0L, result.bookingsInPeriod)
        assertEquals(0.0, result.completionRate)
        assertEquals(0L, result.activeMasters)
        assertNotNull(result.funnelSummary)
    }

    @Test
    fun `getFunnel calculates conversion rates correctly`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)

        // Mock funnel event counts
        whenever(analyticsEventRepository.countByEventNameAndPeriod(eq("page_view"), any(), any())).thenReturn(100)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(eq("master_profile_viewed"), any(), any())).thenReturn(60)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(eq("booking_started"), any(), any())).thenReturn(30)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(eq("booking_confirmed"), any(), any())).thenReturn(20)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(eq("booking_success"), any(), any())).thenReturn(10)

        // getFunnel uses em.createNativeQuery with IN clause — need to mock differently
        val funnelQuery = mock<Query> {
            on { setParameter(any<Int>(), anyOrNull()) } doReturn it
            on { resultList } doReturn listOf(
                arrayOf<Any>("page_view", 100L),
                arrayOf<Any>("master_profile_viewed", 60L),
                arrayOf<Any>("booking_started", 30L),
                arrayOf<Any>("booking_confirmed", 20L),
                arrayOf<Any>("booking_success", 10L),
            )
        }
        whenever(em.createNativeQuery(argThat<String> { contains("event_name IN") })).thenReturn(funnelQuery)

        val result = service.getFunnel(from, to)

        assertEquals(5, result.steps.size)

        // First step: page_view (100)
        assertEquals("page_view", result.steps[0].name)
        assertEquals(100L, result.steps[0].count)
        assertNull(result.steps[0].conversionFromPrevious)
        assertEquals(100.0, result.steps[0].conversionFromFirst)

        // Second step: master_profile_viewed (60) - 60% from previous
        assertEquals("master_profile_viewed", result.steps[1].name)
        assertEquals(60L, result.steps[1].count)
        assertEquals(60.0, result.steps[1].conversionFromPrevious)
        assertEquals(60.0, result.steps[1].conversionFromFirst)

        // Last step: booking_success (10) - 50% from previous (20→10), 10% from first
        assertEquals("booking_success", result.steps[4].name)
        assertEquals(10L, result.steps[4].count)
        assertEquals(50.0, result.steps[4].conversionFromPrevious)
        assertEquals(10.0, result.steps[4].conversionFromFirst)
    }

    @Test
    fun `getRealtime returns RealtimeDto with zero values when no data`() {
        val result = service.getRealtime()

        assertEquals(0L, result.activeUsersNow)
        assertEquals(0L, result.bookingsCreatedToday)
        assertEquals(0L, result.bookingsConfirmedToday)
        assertEquals(0L, result.bookingsCompletedToday)
        assertEquals(0L, result.pendingBookings)
        assertEquals(0L, result.eventsLast5Min)
        assertTrue(result.topEventsLast5Min.isEmpty())
    }
}
