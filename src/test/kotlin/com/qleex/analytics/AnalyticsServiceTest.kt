package com.qleex.analytics

import com.qleex.analytics.dto.*
import com.qleex.analytics.query.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Instant
import java.time.LocalDate

class AnalyticsServiceTest {

    private val TEST_META = AnalyticsResponseMeta(
        generatedAt = Instant.now(),
        periodFrom = LocalDate.of(2025, 6, 1),
        periodTo = LocalDate.of(2025, 6, 30),
        comparisonPeriodFrom = LocalDate.of(2025, 5, 2),
        comparisonPeriodTo = LocalDate.of(2025, 5, 31),
    )

    private val overviewQueries: OverviewQueries = mock()
    private val userQueries: UserQueries = mock()
    private val bookingQueries: BookingQueries = mock()
    private val masterQueries: MasterQueries = mock()
    private val funnelQueries: FunnelQueries = mock()
    private val serviceQueries: ServiceQueries = mock()
    private val realtimeQueries: RealtimeQueries = mock()

    private lateinit var service: AnalyticsService

    @BeforeEach
    fun setUp() {
        service = AnalyticsService(
            overviewQueries, userQueries, bookingQueries,
            masterQueries, funnelQueries, serviceQueries, realtimeQueries,
        )
    }

    @Test
    fun `getOverview delegates to OverviewQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = OverviewDto(
            meta = TEST_META,
            totalUsers = 0, newUsersInPeriod = 0, activeUsersToday = 0,
            totalBookings = 0, bookingsInPeriod = 0, completionRate = 0.0,
            activeMasters = 0, avgConfirmMinutes = null,
            deltaUsers = null, deltaBookings = null, deltaCompletionRate = null,
            deltaMasters = null, funnelSummary = null,
        )
        whenever(overviewQueries.getOverview(any())).thenReturn(expected)

        val result = service.getOverview(from, to)

        assertEquals(expected, result)
        verify(overviewQueries).getOverview(argThat { this.from == from && this.to == to })
    }

    @Test
    fun `getFunnel delegates to FunnelQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = FunnelDto(meta = TEST_META, steps = listOf(
            FunnelStep("page_view", 100, null, 100.0),
            FunnelStep("booking_success", 10, 10.0, 10.0),
        ))
        whenever(funnelQueries.getFunnel(any())).thenReturn(expected)

        val result = service.getFunnel(from, to)

        assertEquals(expected, result)
        assertEquals(2, result.steps.size)
        assertEquals("page_view", result.steps[0].name)
        assertEquals(10.0, result.steps[1].conversionFromFirst)
    }

    @Test
    fun `getRealtime delegates to RealtimeQueries`() {
        val expected = RealtimeDto(
            activeUsersNow = 0, bookingsCreatedToday = 0, bookingsConfirmedToday = 0,
            bookingsCompletedToday = 0, pendingBookings = 0, eventsLast5Min = 0,
            topEventsLast5Min = emptyList(),
        )
        whenever(realtimeQueries.getRealtime()).thenReturn(expected)

        val result = service.getRealtime()

        assertEquals(0L, result.activeUsersNow)
        assertTrue(result.topEventsLast5Min.isEmpty())
    }

    @Test
    fun `getBookingAnalytics delegates to BookingQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = BookingAnalyticsDto(
            meta = TEST_META,
            statusBreakdown = mapOf("COMPLETED" to 10L),
            timeline = emptyList(), avgLeadTimeMinutes = null, avgConfirmTimeMinutes = null,
            peakHours = emptyList(), peakDays = emptyList(),
            completionRate = 100.0, cancellationRate = 0.0, noShowRate = 0.0,
        )
        whenever(bookingQueries.getBookingAnalytics(any())).thenReturn(expected)

        val result = service.getBookingAnalytics(from, to)

        assertEquals(100.0, result.completionRate)
    }

    @Test
    fun `getUserAnalytics delegates to UserQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = UserAnalyticsDto(
            meta = TEST_META,
            dau = 5, wau = 20, mau = 100,
            newUsersTimeline = emptyList(), activeUsersTimeline = emptyList(),
            usersByProvider = emptyMap(), usersByRole = emptyMap(),
            retentionCohorts = emptyList(),
        )
        whenever(userQueries.getUserAnalytics(any())).thenReturn(expected)

        val result = service.getUserAnalytics(from, to)

        assertEquals(5L, result.dau)
        assertEquals(100L, result.mau)
    }

    @Test
    fun `getMasterAnalytics delegates to MasterQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = MasterAnalyticsDto(
            meta = TEST_META,
            totalActive = 15, newInPeriod = 3, avgBookingsPerMaster = 5.0, topMasters = emptyList(),
        )
        whenever(masterQueries.getMasterAnalytics(any())).thenReturn(expected)

        val result = service.getMasterAnalytics(from, to)

        assertEquals(15L, result.totalActive)
    }

    @Test
    fun `getServiceAnalytics delegates to ServiceQueries`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 1, 31)
        val expected = ServiceAnalyticsDto(
            meta = TEST_META,
            topServices = emptyList(), avgPrice = 2000, avgDurationMinutes = 60,
        )
        whenever(serviceQueries.getServiceAnalytics(any())).thenReturn(expected)

        val result = service.getServiceAnalytics(from, to)

        assertEquals(2000, result.avgPrice)
    }
}
