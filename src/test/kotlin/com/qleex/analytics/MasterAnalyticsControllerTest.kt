package com.qleex.analytics

import com.qleex.TestSecurityArgumentResolver
import com.qleex.analytics.dto.*
import com.qleex.analytics.query.MasterSelfAnalyticsQueries
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(MasterAnalyticsController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
@EnableConfigurationProperties(QueryGuardrailProperties::class)
class MasterAnalyticsControllerTest {

    private val MASTER_ID = UUID.randomUUID()
    private val TEST_META = AnalyticsResponseMeta(
        generatedAt = Instant.now(),
        periodFrom = LocalDate.of(2025, 6, 1),
        periodTo = LocalDate.of(2025, 6, 30),
        comparisonPeriodFrom = LocalDate.of(2025, 5, 2),
        comparisonPeriodTo = LocalDate.of(2025, 5, 31),
    )

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var queries: MasterSelfAnalyticsQueries

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Autowired lateinit var guardrails: QueryGuardrailProperties

    @BeforeEach
    fun setUp() {
        val masterUser = testUser(role = Role.MASTER)
        val profile = MasterProfile(
            user = masterUser,
            displayName = "Test Master",
            city = "Екатеринбург",
            timezone = "Asia/Yekaterinburg",
        )
        val idField = MasterProfile::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(profile, MASTER_ID)
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(profile)
    }

    private fun withDates(builder: org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder) =
        builder.param("from", "2025-06-01").param("to", "2025-06-30")

    @Test
    fun `GET dashboard returns 200 with data for master`() {
        val dto = MasterDashboardDto(
            meta = TEST_META,
            totalBookings = 50,
            completedBookings = 40,
            completionRate = 80.0,
            deltaBookings = 10.0,
            deltaCompletionRate = 2.0,
            gmvKopecks = 500000,
            deltaGmvPercent = 15.0,
            uniqueClients = 20,
            avgRating = 4.8,
            reviewCount = 30,
            deltaAvgRating = 0.1,
            bookingTimeline = emptyList(),
            revenueTimeline = emptyList(),
            lifetimeRepeatClientRate = 45.0,
        )
        whenever(queries.getDashboard(eq(MASTER_ID), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/app/masters/me/analytics/dashboard")).with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalBookings").value(50))
            .andExpect(jsonPath("$.data.completionRate").value(80.0))
            .andExpect(jsonPath("$.data.gmvKopecks").value(500000))
    }

    @Test
    fun `GET services returns 200`() {
        val dto = MasterServiceBreakdownDto(
            meta = TEST_META,
            services = listOf(
                ServiceBreakdownItem(
                    serviceId = UUID.randomUUID(),
                    name = "Маникюр",
                    bookings = 20,
                    completed = 18,
                    cancelled = 2,
                    revenueKopecks = 180000,
                    avgRating = 4.9,
                    completionRate = 90.0,
                ),
            ),
        )
        whenever(queries.getServiceBreakdown(eq(MASTER_ID), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/app/masters/me/analytics/services")).with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.services[0].name").value("Маникюр"))
            .andExpect(jsonPath("$.data.services[0].bookings").value(20))
    }

    @Test
    fun `GET peak-times returns 200`() {
        val dto = MasterPeakTimesDto(
            meta = TEST_META,
            peakHours = listOf(HourCount(10, 15), HourCount(14, 12)),
            peakDays = listOf(DayCount("MON", 20), DayCount("FRI", 18)),
        )
        whenever(queries.getPeakTimes(eq(MASTER_ID), any())).thenReturn(dto)

        mockMvc.perform(withDates(get("/api/v1/app/masters/me/analytics/peak-times")).with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.peakHours[0].hour").value(10))
            .andExpect(jsonPath("$.data.peakDays[0].day").value("MON"))
    }

    @Test
    fun `GET dashboard without dates uses default period`() {
        val dto = MasterDashboardDto(
            meta = TEST_META,
            totalBookings = 10,
            completedBookings = 8,
            completionRate = null,
            deltaBookings = null,
            deltaCompletionRate = null,
            gmvKopecks = 100000,
            deltaGmvPercent = null,
            uniqueClients = 5,
            avgRating = null,
            reviewCount = 0,
            deltaAvgRating = null,
            bookingTimeline = emptyList(),
            revenueTimeline = emptyList(),
            lifetimeRepeatClientRate = null,
        )
        whenever(queries.getDashboard(eq(MASTER_ID), any())).thenReturn(dto)

        mockMvc.perform(get("/api/v1/app/masters/me/analytics/dashboard").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalBookings").value(10))
    }

    @Test
    fun `GET dashboard with only from returns 400`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/analytics/dashboard")
                .param("from", "2025-06-01")
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isBadRequest)
    }
}
