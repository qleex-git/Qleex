package com.qleex.admin

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.salons.SalonAlertService
import com.qleex.salons.SalonHealthService
import com.qleex.salons.dto.HealthLevel
import com.qleex.salons.dto.SalonAlertDto
import com.qleex.salons.dto.SalonAlertSeverity
import com.qleex.salons.dto.SalonAlertType
import com.qleex.salons.dto.SalonHealthDto
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.data.domain.PageImpl
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(AdminSalonController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class AdminSalonControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var adminSalonService: AdminSalonService

    @MockitoBean lateinit var salonHealthService: SalonHealthService

    @MockitoBean lateinit var salonAlertService: SalonAlertService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val adminId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")

    private val sampleSummary = AdminSalonSummaryDto(
        id = salonId,
        name = "Test Salon",
        ownerName = "Owner",
        logoUrl = null,
        isActive = true,
        deletionRequested = false,
        masterCount = 3,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    private val sampleDetail = AdminSalonDetailDto(
        id = salonId,
        name = "Test Salon",
        ownerName = "Owner",
        ownerId = UUID.fromString("00000000-0000-0000-0000-000000000010"),
        logoUrl = null,
        description = null,
        isActive = true,
        deletionRequestedAt = null,
        deletionFinalizedAt = null,
        masterCount = 0,
        activeMasterCount = 0,
        masters = emptyList(),
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    @Test
    fun `GET salons returns paged list`() {
        whenever(adminSalonService.listSalons(any(), any(), anyOrNull())).thenReturn(PageImpl(listOf(sampleSummary)))

        mockMvc.perform(get("/api/v1/admin/salons").with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(adminSalonService).listSalons(any(), any(), anyOrNull())
    }

    @Test
    fun `GET salons forwards search query q`() {
        whenever(adminSalonService.listSalons(any(), any(), eq("beauty"))).thenReturn(PageImpl(emptyList()))

        mockMvc.perform(
            get("/api/v1/admin/salons")
                .param("q", "beauty")
                .with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(adminSalonService).listSalons(any(), any(), eq("beauty"))
    }

    @Test
    fun `GET salon by id returns detail`() {
        whenever(adminSalonService.getSalonDetail(salonId)).thenReturn(sampleDetail)

        mockMvc.perform(get("/api/v1/admin/salons/$salonId").with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.id").value(salonId.toString()))
    }

    @Test
    fun `POST pause delegates to service`() {
        val body = ObjectMapper().writeValueAsString(mapOf("reason" to "abuse"))

        mockMvc.perform(
            post("/api/v1/admin/salons/$salonId/pause")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(adminSalonService).forcePause(any(), eq(salonId))
    }

    @Test
    fun `POST unpause delegates to service`() {
        val body = ObjectMapper().writeValueAsString(mapOf("reason" to "ok"))

        mockMvc.perform(
            post("/api/v1/admin/salons/$salonId/unpause")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(adminSalonService).forceUnpause(any(), eq(salonId))
    }

    @Test
    fun `POST force-delete delegates to service`() {
        val body = ObjectMapper().writeValueAsString(mapOf("reason" to "GDPR request"))

        mockMvc.perform(
            post("/api/v1/admin/salons/$salonId/force-delete")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)),
        ).andExpect(status().isOk)

        verify(adminSalonService).forceDelete(any(), eq(salonId))
    }

    @Test
    fun `GET salon health returns dto`() {
        val health = SalonHealthDto(
            salonId = salonId,
            score = 95,
            level = HealthLevel.HEALTHY,
            signals = emptyList(),
        )
        whenever(salonHealthService.computeHealth(salonId)).thenReturn(health)

        mockMvc.perform(get("/api/v1/admin/salons/$salonId/health").with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.score").value(95))
    }

    @Test
    fun `GET salon alerts returns list`() {
        val alert = SalonAlertDto(
            type = SalonAlertType.SALON_INACTIVE,
            severity = SalonAlertSeverity.CRITICAL,
            message = "deactivated",
            salonId = salonId,
            detectedAt = Instant.parse("2025-06-01T00:00:00Z"),
        )
        whenever(salonAlertService.getAlertsForSalon(salonId)).thenReturn(listOf(alert))

        mockMvc.perform(get("/api/v1/admin/salons/$salonId/alerts").with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].type").value("SALON_INACTIVE"))
    }

    @Test
    fun `GET all alerts returns aggregated list`() {
        whenever(salonAlertService.getAlertsForAllSalons()).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/admin/salons/alerts").with(mockUser(role = Role.SUPER_ADMIN, userId = adminId)))
            .andExpect(status().isOk)
    }
}
