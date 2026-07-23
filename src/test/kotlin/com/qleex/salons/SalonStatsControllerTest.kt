package com.qleex.salons

import com.qleex.TestSecurityArgumentResolver
import com.qleex.analytics.QueryGuardrailProperties
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.enums.SlotType
import com.qleex.common.exception.NotFoundException
import com.qleex.mockUser
import com.qleex.salons.dto.SalonDashboardDto
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonMasterDto
import com.qleex.salons.dto.SalonMasterStatsRow
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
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

@WebMvcTest(SalonController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
@EnableConfigurationProperties(QueryGuardrailProperties::class)
class SalonStatsControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var salonService: SalonService

    @MockitoBean lateinit var salonMasterService: SalonMasterService

    @MockitoBean lateinit var salonCalendarQueryService: SalonCalendarQueryService

    @MockitoBean lateinit var slotAvailabilityService: SlotAvailabilityService

    @MockitoBean lateinit var salonMasterScheduleService: SalonMasterScheduleService

    @MockitoBean lateinit var salonAnalyticsQueries: SalonAnalyticsQueries

    @MockitoBean lateinit var salonClientService: SalonClientService

    @MockitoBean lateinit var salonClientExportService: SalonClientExportService

    @MockitoBean lateinit var salonCatalogService: SalonCatalogService

    @MockitoBean lateinit var salonServiceCatalogService: SalonServiceCatalogService

    @MockitoBean lateinit var crossMasterRecoveryService: CrossMasterRecoveryService

    @MockitoBean lateinit var teamChatService: com.qleex.salons.teamchat.TeamChatService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var salonLifecycleService: SalonLifecycleService

    @MockitoBean lateinit var salonBookingService: SalonBookingService

    @MockitoBean lateinit var salonCatalogSearchService: SalonCatalogSearchService

    @MockitoBean lateinit var salonResourceService: com.qleex.salons.SalonResourceService

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val masterId1 = UUID.fromString("00000000-0000-0000-0000-000000000061")
    private val masterId2 = UUID.fromString("00000000-0000-0000-0000-000000000062")

    private val testMeta = AnalyticsResponseMeta(
        generatedAt = Instant.now(),
        periodFrom = LocalDate.of(2025, 6, 1),
        periodTo = LocalDate.of(2025, 6, 30),
        comparisonPeriodFrom = LocalDate.of(2025, 5, 2),
        comparisonPeriodTo = LocalDate.of(2025, 5, 31),
    )

    private fun sampleSalonDto() = SalonDto(
        id = salonId,
        name = "Beauty Studio",
        description = null,
        logoUrl = null,
        primaryColor = "#FF69B4",
        masterCount = 2,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    private fun sampleMasterDto(id: UUID, name: String) = SalonMasterDto(
        id = id,
        displayName = name,
        avatarUrl = null,
        bio = null,
        sortOrder = 0,
        schedule = emptyList(),
        services = emptyList(),
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
        bufferMinutes = 0,
        slotStepMinutes = 15,
        slotType = SlotType.FIXED,
        vacationStart = null,
        vacationEnd = null,
        onVacation = false,
        rating = null,
        reviewCount = 0,
    )

    @BeforeEach
    fun setUp() {
        whenever(salonService.getMySalon(any())).thenReturn(sampleSalonDto())
        whenever(salonMasterService.listMasters(eq(salonId))).thenReturn(
            listOf(sampleMasterDto(masterId1, "Анна"), sampleMasterDto(masterId2, "Мария")),
        )
    }

    private fun sampleDashboard() = SalonDashboardDto(
        meta = testMeta,
        activeMasterCount = 2,
        totalBookings = 50,
        completedBookings = 40,
        completionRate = 80.0,
        noShowCount = 2,
        deltaBookingsPercent = 10.0,
        deltaGmvPercent = 15.0,
        gmvKopecks = 500000,
        platformFeeKopecks = 50000,
        uniqueClients = 20,
        avgRating = 4.8,
        reviewCount = 30,
        bookingTimeline = emptyList(),
        revenueTimeline = emptyList(),
        masters = listOf(
            SalonMasterStatsRow(
                salonMasterId = masterId1,
                displayName = "Анна",
                avatarUrl = null,
                totalBookings = 30,
                completedBookings = 25,
                completionRate = 83.3,
                gmvKopecks = 300000,
                avgRating = 4.9,
                reviewCount = 20,
                uniqueClients = 15,
            ),
            SalonMasterStatsRow(
                salonMasterId = masterId2,
                displayName = "Мария",
                avatarUrl = null,
                totalBookings = 20,
                completedBookings = 15,
                completionRate = 75.0,
                gmvKopecks = 200000,
                avgRating = 4.6,
                reviewCount = 10,
                uniqueClients = 10,
            ),
        ),
    )

    @Test
    fun `GET salon stats returns 200 with dashboard data`() {
        whenever(salonAnalyticsQueries.getDashboard(any(), eq(2), any())).thenReturn(sampleDashboard())

        mockMvc.perform(
            get("/api/v1/app/salons/me/stats")
                .param("from", "2025-06-01")
                .param("to", "2025-06-30")
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalBookings").value(50))
            .andExpect(jsonPath("$.data.completedBookings").value(40))
            .andExpect(jsonPath("$.data.completionRate").value(80.0))
            .andExpect(jsonPath("$.data.gmvKopecks").value(500000))
            .andExpect(jsonPath("$.data.activeMasterCount").value(2))
            .andExpect(jsonPath("$.data.masters").isArray)
            .andExpect(jsonPath("$.data.masters.length()").value(2))
            .andExpect(jsonPath("$.data.masters[0].displayName").value("Анна"))
            .andExpect(jsonPath("$.data.masters[0].totalBookings").value(30))
    }

    @Test
    fun `GET salon stats without dates uses default period`() {
        whenever(salonAnalyticsQueries.getDashboard(any(), eq(2), any())).thenReturn(sampleDashboard())

        mockMvc.perform(get("/api/v1/app/salons/me/stats").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalBookings").value(50))
    }

    @Test
    fun `GET salon stats with only from returns 400`() {
        mockMvc.perform(
            get("/api/v1/app/salons/me/stats")
                .param("from", "2025-06-01")
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `GET salon stats for non-salon-owner returns 404`() {
        whenever(salonService.getMySalon(any())).thenThrow(NotFoundException("Салон не найден"))

        mockMvc.perform(
            get("/api/v1/app/salons/me/stats")
                .param("from", "2025-06-01")
                .param("to", "2025-06-30")
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isNotFound)
    }

    @Test
    fun `GET salon stats includes delta fields`() {
        whenever(salonAnalyticsQueries.getDashboard(any(), eq(2), any())).thenReturn(sampleDashboard())

        mockMvc.perform(
            get("/api/v1/app/salons/me/stats")
                .param("from", "2025-06-01")
                .param("to", "2025-06-30")
                .with(mockUser(Role.MASTER)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.deltaBookingsPercent").value(10.0))
            .andExpect(jsonPath("$.data.deltaGmvPercent").value(15.0))
            .andExpect(jsonPath("$.data.noShowCount").value(2))
            .andExpect(jsonPath("$.data.platformFeeKopecks").value(50000))
            .andExpect(jsonPath("$.data.uniqueClients").value(20))
            .andExpect(jsonPath("$.data.avgRating").value(4.8))
            .andExpect(jsonPath("$.data.reviewCount").value(30))
    }
}
