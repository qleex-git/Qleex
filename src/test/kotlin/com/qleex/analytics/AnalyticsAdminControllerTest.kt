package com.qleex.analytics

import com.qleex.TestSecurityArgumentResolver
import com.qleex.analytics.alerting.AlertingService
import com.qleex.analytics.alerting.dto.AlertIncidentDto
import com.qleex.analytics.dto.*
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(AnalyticsAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
@org.springframework.boot.context.properties.EnableConfigurationProperties(QueryGuardrailProperties::class)
class AnalyticsAdminControllerTest {

    private val TEST_META = AnalyticsResponseMeta(
        generatedAt = Instant.now(),
        periodFrom = LocalDate.of(2025, 6, 1),
        periodTo = LocalDate.of(2025, 6, 30),
        comparisonPeriodFrom = LocalDate.of(2025, 5, 2),
        comparisonPeriodTo = LocalDate.of(2025, 5, 31),
    )

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var analyticsService: AnalyticsService

    @MockitoBean lateinit var perMasterQueries: com.qleex.analytics.query.PerMasterQueries

    @MockitoBean lateinit var perClientQueries: com.qleex.analytics.query.PerClientQueries

    @MockitoBean lateinit var masterSelfAnalyticsQueries: com.qleex.analytics.query.MasterSelfAnalyticsQueries

    @MockitoBean lateinit var masterOpsQueries: com.qleex.analytics.query.MasterOpsQueries

    @MockitoBean lateinit var cohortQueries: com.qleex.analytics.query.CohortQueries

    @MockitoBean lateinit var trustSafetyQueries: com.qleex.analytics.query.TrustSafetyQueries

    @MockitoBean lateinit var bookingFunnelQueries: com.qleex.analytics.query.BookingFunnelQueries

    @MockitoBean lateinit var bookingRevenueQueries: com.qleex.analytics.query.BookingRevenueQueries

    @MockitoBean lateinit var adminAuditService: com.qleex.audit.AdminAuditService

    @MockitoBean lateinit var revenueQueries: com.qleex.analytics.query.RevenueQueries

    @MockitoBean lateinit var onboardingQueries: com.qleex.analytics.query.OnboardingQueries

    @MockitoBean lateinit var clientInsightsQueries: com.qleex.analytics.query.ClientInsightsQueries

    @MockitoBean lateinit var notificationAnalyticsQueries: com.qleex.analytics.query.NotificationAnalyticsQueries

    @MockitoBean lateinit var healthQueries: com.qleex.analytics.query.HealthQueries

    @MockitoBean lateinit var supportAnalyticsQueries: com.qleex.analytics.query.SupportAnalyticsQueries

    @MockitoBean lateinit var geographicQueries: com.qleex.analytics.query.GeographicQueries

    @MockitoBean lateinit var searchAnalyticsQueries: com.qleex.analytics.query.SearchAnalyticsQueries

    @MockitoBean lateinit var alertingService: AlertingService

    @MockitoBean lateinit var eventQualityMetrics: com.qleex.analytics.catalog.EventQualityMetrics

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Autowired lateinit var guardrails: QueryGuardrailProperties

    private fun withDates(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) =
        builder.param("from", "2025-06-01").param("to", "2025-06-30")

    @Test
    fun `GET overview returns overview data`() {
        val overview = OverviewDto(
            meta = TEST_META,
            totalUsers = 100, newUsersInPeriod = 10, activeUsersToday = 5,
            totalBookings = 50, bookingsInPeriod = 20, completionRate = 80.0,
            activeMasters = 15, avgConfirmMinutes = 30.0,
            deltaUsers = 10.0, deltaBookings = 5.0, deltaCompletionRate = 2.0,
            deltaMasters = 3.0, funnelSummary = null,
        )
        whenever(analyticsService.getOverview(any(), any())).thenReturn(overview)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/overview")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalUsers").value(100))
            .andExpect(jsonPath("$.data.completionRate").value(80.0))
    }

    @Test
    fun `GET users returns user analytics`() {
        val dto = UserAnalyticsDto(
            meta = TEST_META,
            dau = 10, wau = 50, mau = 200,
            newUsersTimeline = emptyList(), activeUsersTimeline = emptyList(),
            usersByProvider = mapOf("PHONE" to 100L, "TELEGRAM" to 50L),
            usersByRole = mapOf("CLIENT" to 130L, "MASTER" to 20L),
            retentionCohorts = emptyList(),
        )
        whenever(analyticsService.getUserAnalytics(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/users")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.dau").value(10))
            .andExpect(jsonPath("$.data.mau").value(200))
    }

    @Test
    fun `GET bookings returns booking analytics`() {
        val dto = BookingAnalyticsDto(
            meta = TEST_META,
            statusBreakdown = mapOf("COMPLETED" to 10L, "CANCELLED" to 2L),
            timeline = emptyList(), avgLeadTimeMinutes = 120.0, avgConfirmTimeMinutes = 30.0,
            peakHours = emptyList(), peakDays = emptyList(),
            completionRate = 83.3, cancellationRate = 16.7, noShowRate = 0.0,
        )
        whenever(analyticsService.getBookingAnalytics(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/bookings")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.completionRate").value(83.3))
    }

    @Test
    fun `GET master services returns service breakdown for admin`() {
        val masterId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000010")
        val dto = com.qleex.analytics.dto.MasterServiceBreakdownDto(
            meta = TEST_META,
            services = listOf(
                com.qleex.analytics.dto.ServiceBreakdownItem(
                    serviceId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000020"),
                    name = "Стрижка", bookings = 5, completed = 4, cancelled = 1,
                    revenueKopecks = 200000, avgRating = 4.8, completionRate = 80.0,
                ),
            ),
        )
        whenever(masterSelfAnalyticsQueries.getServiceBreakdown(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/masters/$masterId/services")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.services[0].name").value("Стрижка"))
    }

    @Test
    fun `GET master peak-times returns peak data for admin`() {
        val masterId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000010")
        val dto = com.qleex.analytics.dto.MasterPeakTimesDto(
            meta = TEST_META,
            peakHours = listOf(com.qleex.analytics.dto.HourCount(hour = 14, count = 9)),
            peakDays = listOf(com.qleex.analytics.dto.DayCount(day = "MONDAY", count = 12)),
        )
        whenever(masterSelfAnalyticsQueries.getPeakTimes(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/masters/$masterId/peak-times")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.peakHours[0].hour").value(14))
    }

    @Test
    fun `GET master ops returns operational metrics`() {
        val masterId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000010")
        val dto = com.qleex.analytics.dto.MasterOpsDto(
            meta = TEST_META, totalBookings = 20, completionRate = 85.0, noShowRate = 5.0,
            cancellationRate = 10.0, responseP50Minutes = 12.0, responseP75Minutes = 40.0,
            leadTimeMedianHours = 36.0, rebookingRate = 45.0,
        )
        whenever(masterOpsQueries.getOps(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/masters/$masterId/ops")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.noShowRate").value(5.0))
    }

    @Test
    fun `GET master services forbidden for non-analytics role`() {
        val masterId = java.util.UUID.fromString("00000000-0000-0000-0000-000000000010")
        mockMvc.perform(withDates(get("/api/v1/admin/analytics/masters/$masterId/services")).with(mockUser(Role.SUPPORT)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `GET masters returns master analytics`() {
        val dto = MasterAnalyticsDto(
            meta = TEST_META,
            totalActive = 15, newInPeriod = 3, avgBookingsPerMaster = 5.0, topMasters = emptyList(),
        )
        whenever(analyticsService.getMasterAnalytics(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/masters")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalActive").value(15))
    }

    @Test
    fun `GET funnel returns funnel data`() {
        val dto = FunnelDto(meta = TEST_META, steps = listOf(
            FunnelStep("page_view", 1000, null, 100.0),
            FunnelStep("booking_started", 200, 20.0, 20.0),
        ))
        whenever(analyticsService.getFunnel(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/funnel")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.steps[0].name").value("page_view"))
            .andExpect(jsonPath("$.data.steps[1].count").value(200))
    }

    @Test
    fun `GET services returns service analytics`() {
        val dto = ServiceAnalyticsDto(
            meta = TEST_META,
            topServices = emptyList(), avgPrice = 2000, avgDurationMinutes = 60,
        )
        whenever(analyticsService.getServiceAnalytics(any(), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/services")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.avgPrice").value(2000))
    }

    @Test
    fun `GET realtime returns realtime data`() {
        val dto = RealtimeDto(
            activeUsersNow = 5, bookingsCreatedToday = 10, bookingsConfirmedToday = 8,
            bookingsCompletedToday = 3, pendingBookings = 5, eventsLast5Min = 50,
            topEventsLast5Min = listOf(EventCount("page_view", 30)),
        )
        whenever(analyticsService.getRealtime()).thenReturn(dto)

        mockMvc.perform(get("/api/v1/admin/analytics/realtime").with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.activeUsersNow").value(5))
            .andExpect(jsonPath("$.data.topEventsLast5Min[0].eventName").value("page_view"))
    }

    // --- Alerting ---

    private fun testAlertDto(
        indicatorName: String = "test_indicator",
        resolvedAt: Instant? = null,
        acknowledgedAt: Instant? = null,
    ) = AlertIncidentDto(
        id = UUID.randomUUID(),
        indicatorName = indicatorName,
        severity = "warning",
        currentValue = 10,
        threshold = 5,
        policyVersion = 1,
        startedAt = Instant.now(),
        resolvedAt = resolvedAt,
        lastEvaluatedAt = Instant.now(),
        notificationSentAt = null,
        graceRemaining = 2,
        acknowledgedAt = acknowledgedAt,
    )

    @Test
    fun `GET alerts returns open incidents`() {
        val dto = testAlertDto()
        whenever(alertingService.getOpenIncidents()).thenReturn(listOf(dto))

        mockMvc.perform(get("/api/v1/admin/analytics/alerts").with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].indicatorName").value("test_indicator"))
    }

    @Test
    fun `GET alerts history returns resolved incidents`() {
        val dto = testAlertDto(resolvedAt = Instant.now())
        whenever(alertingService.getHistory(any())).thenReturn(listOf(dto))

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/alerts/history")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].indicatorName").value("test_indicator"))
            .andExpect(jsonPath("$.data[0].resolvedAt").isNotEmpty)
    }

    @Test
    fun `POST alerts acknowledge returns acknowledged incident`() {
        val id = UUID.randomUUID()
        val dto = testAlertDto(acknowledgedAt = Instant.now())
        whenever(alertingService.acknowledge(any(), any())).thenReturn(dto)

        mockMvc.perform(post("/api/v1/admin/analytics/alerts/$id/acknowledge").with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.acknowledgedAt").isNotEmpty)
    }

    @Test
    fun `GET events quality returns quality metrics`() {
        val dto = com.qleex.analytics.catalog.EventQualityDto(
            totalEvents = 1000,
            globalUnknownRate = 2.5,
            perEvent = emptyList(),
            perCategory = emptyList(),
            searchReadiness = com.qleex.analytics.catalog.SearchReadiness(
                ready = false, requiredEventsPresent = false,
                maxMissingPropRate = 0.0, searchCategoryCoverage = 0.0,
            ),
        )
        whenever(eventQualityMetrics.getQuality()).thenReturn(dto)

        mockMvc.perform(get("/api/v1/admin/analytics/events/quality").with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalEvents").value(1000))
            .andExpect(jsonPath("$.data.searchReadiness.ready").value(false))
    }

    @Test
    fun `GET geographic returns geographic analytics`() {
        val dto = GeographicAnalyticsDto(
            meta = TEST_META,
            cities = listOf(CityMetrics(city = "екатеринбург", bookings = 50, revenueKopecks = 100000, masters = 5, growthPercent = 10.0)),
        )
        whenever(geographicQueries.getGeographicAnalytics(any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/geographic")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.cities[0].city").value("екатеринбург"))
            .andExpect(jsonPath("$.data.cities[0].bookings").value(50))
    }

    @Test
    fun `GET search returns search analytics`() {
        val dto = SearchAnalyticsDto(
            meta = TEST_META,
            topQueries = listOf(SearchQueryItem("маникюр", 100)),
            noResultQueries = emptyList(),
            totalSearches = 500,
            ready = true,
            readinessDetail = com.qleex.analytics.catalog.SearchReadiness(
                ready = true, requiredEventsPresent = true,
                maxMissingPropRate = 0.0, searchCategoryCoverage = 100.0,
            ),
        )
        whenever(searchAnalyticsQueries.getSearchAnalytics(any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/search")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalSearches").value(500))
            .andExpect(jsonPath("$.data.ready").value(true))
            .andExpect(jsonPath("$.data.topQueries[0].query").value("маникюр"))
    }

    @Test
    fun `GET support returns support analytics`() {
        val dto = com.qleex.analytics.dto.SupportAnalyticsDto(
            meta = TEST_META,
            totalTickets = 50,
            openTickets = 10,
            avgFirstReplyMinutes = 120.0,
            medianFirstReplyMinutes = 90.0,
            p95FirstReplyMinutes = 300.0,
            avgResolutionMinutes = 1440.0,
            medianResolutionMinutes = 720.0,
            byStatus = mapOf("OPEN" to 10L, "RESOLVED" to 30L),
            byType = mapOf("GENERAL" to 40L, "COMPLAINT" to 10L),
            byCategory = mapOf("TECHNICAL" to 20L, "PAYMENT" to 15L),
            bySeverity = mapOf("STANDARD" to 45L, "URGENT" to 5L),
            timeline = emptyList(),
            backlog = com.qleex.analytics.dto.SupportBacklogDto(5, 3, 1, 1, 4),
            agentWorkload = emptyList(),
            isBackfilledDataIncluded = false,
            avgCsat = 4.5,
            csatCount = 12,
        )
        whenever(supportAnalyticsQueries.getSupportAnalytics(any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/admin/analytics/support")).with(mockUser(Role.ADMIN)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalTickets").value(50))
            .andExpect(jsonPath("$.data.openTickets").value(10))
            .andExpect(jsonPath("$.data.avgFirstReplyMinutes").value(120.0))
    }
}
