package com.qleex.salons

import com.qleex.TestSecurityArgumentResolver
import com.qleex.analytics.QueryGuardrailProperties
import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.enums.SlotType
import com.qleex.mockUser
import com.qleex.salons.dto.SalonDto
import com.qleex.salons.dto.SalonMasterDto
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(SalonController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class SalonControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var salonService: SalonService

    @MockitoBean lateinit var salonMasterService: SalonMasterService

    @MockitoBean lateinit var salonCalendarQueryService: SalonCalendarQueryService

    @MockitoBean lateinit var salonMasterScheduleService: SalonMasterScheduleService

    @MockitoBean lateinit var salonAnalyticsQueries: SalonAnalyticsQueries

    @MockitoBean lateinit var salonClientService: SalonClientService

    @MockitoBean lateinit var salonClientExportService: SalonClientExportService

    @MockitoBean lateinit var salonCatalogService: SalonCatalogService

    @MockitoBean lateinit var salonServiceCatalogService: SalonServiceCatalogService

    @MockitoBean lateinit var crossMasterRecoveryService: CrossMasterRecoveryService

    @MockitoBean lateinit var teamChatService: com.qleex.salons.teamchat.TeamChatService

    @MockitoBean lateinit var slotAvailabilityService: SlotAvailabilityService

    @MockitoBean lateinit var salonLifecycleService: SalonLifecycleService

    @MockitoBean lateinit var salonBookingService: SalonBookingService

    @MockitoBean lateinit var salonCatalogSearchService: SalonCatalogSearchService

    @MockitoBean lateinit var guardrails: QueryGuardrailProperties

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var salonResourceService: com.qleex.salons.SalonResourceService

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private fun sampleSalonDto() = SalonDto(
        id = salonId,
        name = "Beauty Studio",
        description = null,
        logoUrl = null,
        primaryColor = "#FF69B4",
        masterCount = 3,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    @Test
    fun `GET public salon returns salon`() {
        whenever(salonService.getSalon(salonId)).thenReturn(sampleSalonDto())

        mockMvc.perform(get("/api/v1/public/salons/$salonId"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.name").value("Beauty Studio"))
            .andExpect(jsonPath("$.data.masterCount").value(3))
    }

    @Test
    fun `GET my salon returns salon for MASTER`() {
        whenever(salonService.getMySalon(any())).thenReturn(sampleSalonDto())

        mockMvc.perform(get("/api/v1/app/salons/me").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.name").value("Beauty Studio"))
    }

    @Test
    fun `POST create salon returns 201`() {
        whenever(salonService.createSalon(any(), any())).thenReturn(sampleSalonDto())

        mockMvc.perform(
            post("/api/v1/app/salons")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Beauty Studio"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.name").value("Beauty Studio"))
    }

    @Test
    fun `POST create salon returns 400 for blank name`() {
        mockMvc.perform(
            post("/api/v1/app/salons")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":""}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT update salon returns 200`() {
        whenever(salonService.updateSalon(any(), any())).thenReturn(sampleSalonDto())

        mockMvc.perform(
            put("/api/v1/app/salons/me")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Updated Studio"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
    }

    @Test
    fun `POST invite master returns 200`() {
        mockMvc.perform(
            post("/api/v1/app/salons/me/masters/$masterId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(salonService).inviteMaster(any(), eq(masterId))
    }

    @Test
    fun `POST create salon with invalid logoUrl returns 400`() {
        mockMvc.perform(
            post("/api/v1/app/salons")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"Studio","logoUrl":"http://evil.com/logo.png"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `PUT update salon with invalid logoUrl returns 400`() {
        mockMvc.perform(
            put("/api/v1/app/salons/me")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"logoUrl":"http://evil.com/logo.png"}""")
        )
            .andExpect(status().isBadRequest)
    }

    @Test
    fun `DELETE remove master returns 200`() {
        mockMvc.perform(
            delete("/api/v1/app/salons/me/masters/$masterId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(salonService).removeMaster(any(), eq(masterId))
    }

    // --- «сетка записи» for a salon master: PUT .../salon-masters/{id}/slot-step ---

    private fun sampleSalonMasterDto(step: Int, type: SlotType) = SalonMasterDto(
        id = masterId,
        displayName = "Анна",
        avatarUrl = null,
        bio = null,
        sortOrder = 0,
        bufferMinutes = 0,
        slotStepMinutes = step,
        slotType = type,
        vacationStart = null,
        vacationEnd = null,
        onVacation = false,
        schedule = emptyList(),
        services = emptyList(),
        rating = null,
        reviewCount = 0,
        createdAt = Instant.parse("2025-01-01T00:00:00Z"),
    )

    @Test
    fun `PUT salon-master slot-step sets the step and the optional type`() {
        whenever(salonMasterScheduleService.setSlotStep(any(), eq(masterId), eq(30), anyOrNull()))
            .thenReturn(sampleSalonMasterDto(30, SlotType.PACKED))

        mockMvc.perform(
            put("/api/v1/app/salons/me/salon-masters/$masterId/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":30,"slotType":"PACKED"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.slotStepMinutes").value(30))
            .andExpect(jsonPath("$.data.slotType").value("PACKED"))

        verify(salonMasterScheduleService).setSlotStep(any(), eq(masterId), eq(30), eq(SlotType.PACKED))
    }

    @Test
    fun `PUT salon-master schedule-config switches the master to a CYCLIC rotation`() {
        whenever(salonMasterScheduleService.setScheduleConfig(any(), eq(masterId), any()))
            .thenReturn(
                sampleSalonMasterDto(15, SlotType.FIXED).copy(
                    scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC,
                    cycleWorkDays = 2,
                    cycleOffDays = 2,
                    cycleAnchorDate = java.time.LocalDate.parse("2026-08-01"),
                    cycleStartTime = java.time.LocalTime.parse("09:00"),
                    cycleEndTime = java.time.LocalTime.parse("21:00"),
                ),
            )

        mockMvc.perform(
            put("/api/v1/app/salons/me/salon-masters/$masterId/schedule-config")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """{"scheduleType":"CYCLIC","cycleWorkDays":2,"cycleOffDays":2,
                       "cycleAnchorDate":"2026-08-01","cycleStartTime":"09:00","cycleEndTime":"21:00"}""",
                ),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.scheduleType").value("CYCLIC"))
            .andExpect(jsonPath("$.data.cycleWorkDays").value(2))

        verify(salonMasterScheduleService).setScheduleConfig(any(), eq(masterId), any())
    }

    @Test
    fun `PUT salon-master slot-step keeps the pre-type body valid and leaves the type alone`() {
        whenever(salonMasterScheduleService.setSlotStep(any(), eq(masterId), eq(60), anyOrNull()))
            .thenReturn(sampleSalonMasterDto(60, SlotType.FIXED))

        mockMvc.perform(
            put("/api/v1/app/salons/me/salon-masters/$masterId/slot-step")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"slotStepMinutes":60}""")
        )
            .andExpect(status().isOk)

        // null type reaches the service = "preserve as is".
        verify(salonMasterScheduleService).setSlotStep(any(), eq(masterId), eq(60), eq(null))
    }

    @Test
    fun `PUT salon-master slot-step rejects an off-grid step and an unknown type`() {
        for (body in listOf("""{"slotStepMinutes":7}""", """{}""", """{"slotStepMinutes":30,"slotType":"SPREAD"}""")) {
            mockMvc.perform(
                put("/api/v1/app/salons/me/salon-masters/$masterId/slot-step")
                    .with(mockUser(Role.MASTER))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body)
            )
                .andExpect(status().isBadRequest)
        }

        verify(salonMasterScheduleService, never()).setSlotStep(any(), any(), any(), anyOrNull())
    }
}
