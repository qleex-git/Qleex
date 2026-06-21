package com.qleex.bookings.recurring

import com.qleex.TestSecurityArgumentResolver
import com.qleex.bookings.recurring.dto.RecurringBookingDto
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(RecurringBookingController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class RecurringBookingControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var recurringBookingService: RecurringBookingService

    @MockitoBean lateinit var masterRecurringBookingService: MasterRecurringBookingService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val seriesId = UUID.fromString("00000000-0000-0000-0000-000000000600")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    private val sample = RecurringBookingDto(
        id = seriesId,
        clientId = clientId,
        masterId = masterId,
        masterName = "Master",
        serviceId = serviceId,
        serviceTitle = "Haircut",
        intervalWeeks = 4,
        dayOfWeek = "MONDAY",
        preferredTime = "10:00",
        status = RecurringBookingStatus.ACTIVE,
        endsOn = null,
        nextOccurrenceDate = LocalDate.of(2025, 6, 16),
        cancellationReason = null,
        createdAt = Instant.parse("2025-06-01T00:00:00Z"),
    )

    @Test
    fun `GET returns my series for client`() {
        whenever(recurringBookingService.getMySeries(any())).thenReturn(listOf(sample))

        mockMvc.perform(
            get("/api/v1/app/recurring-bookings").with(mockUser(role = Role.CLIENT, userId = clientId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(seriesId.toString()))
    }

    @Test
    fun `DELETE cancels series as client`() {
        whenever(recurringBookingService.cancelByClient(any(), eq(seriesId))).thenReturn(sample.copy(status = RecurringBookingStatus.CANCELLED))

        mockMvc.perform(
            delete("/api/v1/app/recurring-bookings/$seriesId").with(mockUser(role = Role.CLIENT, userId = clientId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.status").value("CANCELLED"))
    }

    @Test
    fun `POST cancel as master succeeds with MASTER role`() {
        whenever(recurringBookingService.cancelByMaster(any(), eq(seriesId))).thenReturn(sample.copy(status = RecurringBookingStatus.CANCELLED))

        mockMvc.perform(
            post("/api/v1/app/recurring-bookings/$seriesId/cancel")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isOk)

        verify(recurringBookingService).cancelByMaster(any(), eq(seriesId))
    }

    @Test
    fun `POST cancel as master is forbidden for CLIENT role`() {
        mockMvc.perform(
            post("/api/v1/app/recurring-bookings/$seriesId/cancel")
                .with(mockUser(role = Role.CLIENT, userId = clientId)),
        ).andExpect(status().isForbidden)
    }
}
