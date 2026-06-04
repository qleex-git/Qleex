package com.qleex.bookings.intent

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.bookings.intent.entity.BookingIntent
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
import java.util.UUID

@WebMvcTest(BookingIntentController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class BookingIntentControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var intentService: BookingIntentService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val intentId = UUID.fromString("00000000-0000-0000-0000-000000000400")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")

    @Test
    fun `POST creates intent and returns 201 with id`() {
        val intent = mock<BookingIntent>().also {
            whenever(it.id).thenReturn(intentId)
        }
        whenever(intentService.recordIntent(any(), any())).thenReturn(intent)
        val body = ObjectMapper().writeValueAsString(
            mapOf("masterId" to masterId, "serviceId" to serviceId, "desiredStart" to "2025-06-01T10:00:00Z"),
        )

        mockMvc.perform(
            post("/api/v1/app/booking-intents")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.id").value(intentId.toString()))
    }

    @Test
    fun `DELETE dismisses intent and returns 204`() {
        mockMvc.perform(
            delete("/api/v1/app/booking-intents/$intentId")
                .with(mockUser(role = Role.CLIENT, userId = userId)),
        ).andExpect(status().isNoContent)

        verify(intentService).dismissIntent(any(), eq(intentId))
    }

    private inline fun <reified T : Any> mock(): T = org.mockito.kotlin.mock()
}
