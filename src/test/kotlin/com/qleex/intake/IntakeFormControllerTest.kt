package com.qleex.intake

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.intake.dto.IntakeFormDto
import com.qleex.intake.dto.IntakeResponseDto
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
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Instant
import java.util.UUID

@WebMvcTest(IntakeFormController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class IntakeFormControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var intakeFormService: IntakeFormService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val formId = UUID.fromString("00000000-0000-0000-0000-000000000800")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    private val sampleForm = IntakeFormDto(
        id = formId,
        serviceId = serviceId,
        name = "Pre-visit",
        questions = emptyList(),
        active = true,
    )

    private val sampleResponse = IntakeResponseDto(
        id = UUID.fromString("00000000-0000-0000-0000-000000000900"),
        questions = emptyList(),
        answers = emptyList(),
        submittedAt = Instant.parse("2025-06-01T00:00:00Z"),
    )

    @Test
    fun `POST master creates intake form returns 201`() {
        whenever(intakeFormService.create(any(), any())).thenReturn(sampleForm)
        val body = ObjectMapper().writeValueAsString(
            mapOf("serviceId" to serviceId, "name" to "Pre-visit", "questions" to emptyList<Any>()),
        )

        mockMvc.perform(
            post("/api/v1/app/masters/me/intake-forms")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.id").value(formId.toString()))
    }

    @Test
    fun `PUT master updates intake form`() {
        whenever(intakeFormService.update(any(), eq(formId), any())).thenReturn(sampleForm)
        val body = ObjectMapper().writeValueAsString(
            mapOf("serviceId" to serviceId, "name" to "Updated", "questions" to emptyList<Any>()),
        )

        mockMvc.perform(
            put("/api/v1/app/masters/me/intake-forms/$formId")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isOk)
    }

    @Test
    fun `DELETE master removes intake form returns 204`() {
        mockMvc.perform(
            delete("/api/v1/app/masters/me/intake-forms/$formId")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isNoContent)

        verify(intakeFormService).delete(any(), eq(formId))
    }

    @Test
    fun `GET master lists intake forms`() {
        whenever(intakeFormService.list(any())).thenReturn(listOf(sampleForm))

        mockMvc.perform(
            get("/api/v1/app/masters/me/intake-forms").with(mockUser(role = Role.MASTER, userId = masterUserId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(formId.toString()))
    }

    @Test
    fun `GET master gets response for booking`() {
        whenever(intakeFormService.getResponseForMaster(any(), eq(bookingId))).thenReturn(sampleResponse)

        mockMvc.perform(
            get("/api/v1/app/masters/me/bookings/$bookingId/intake")
                .with(mockUser(role = Role.MASTER, userId = masterUserId)),
        ).andExpect(status().isOk)
    }

    @Test
    fun `GET client gets form for booking`() {
        whenever(intakeFormService.getFormForBooking(any(), eq(bookingId))).thenReturn(sampleForm)

        mockMvc.perform(
            get("/api/v1/app/bookings/$bookingId/intake-form")
                .with(mockUser(role = Role.CLIENT, userId = clientId)),
        ).andExpect(status().isOk)
    }

    @Test
    fun `POST client submits intake response returns 201`() {
        whenever(intakeFormService.submitResponse(any(), eq(bookingId), any())).thenReturn(sampleResponse)
        val body = ObjectMapper().writeValueAsString(mapOf("answers" to emptyList<Any>()))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/intake-response")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.CLIENT, userId = clientId)),
        ).andExpect(status().isCreated)
    }

    @Test
    fun `master endpoints are forbidden for CLIENT role`() {
        mockMvc.perform(
            get("/api/v1/app/masters/me/intake-forms").with(mockUser(role = Role.CLIENT)),
        ).andExpect(status().isForbidden)
    }
}
