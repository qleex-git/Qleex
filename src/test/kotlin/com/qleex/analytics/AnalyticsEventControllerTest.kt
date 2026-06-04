package com.qleex.analytics

import com.qleex.TestSecurityArgumentResolver
import com.qleex.WithMockQleeUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@WebMvcTest(AnalyticsEventController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class AnalyticsEventControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var analyticsEventService: AnalyticsEventService

    @MockitoBean
    private lateinit var jwtService: JwtService

    @MockitoBean
    private lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean
    private lateinit var rateLimitFilter: RateLimitFilter

    @MockitoBean
    private lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean
    private lateinit var clientIpResolver: com.qleex.security.ClientIpResolver

    @Test
    fun `POST public events returns 200 and calls service`() {
        val body = """
            {
                "events": [
                    {"eventName": "page_view", "sessionId": "sess-1"}
                ]
            }
        """.trimIndent()

        mockMvc.perform(
            post("/api/v1/public/events")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(analyticsEventService).trackEvents(
            any(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
        )
    }

    @Test
    @WithMockQleeUser(role = Role.CLIENT)
    fun `POST authenticated events returns 200 and passes userId`() {
        val body = """
            {
                "events": [
                    {"eventName": "booking_started", "sessionId": "sess-2"}
                ]
            }
        """.trimIndent()

        mockMvc.perform(
            post("/api/v1/app/events")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(analyticsEventService).trackEvents(
            any(),
            any(),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
        )
    }

    @Test
    fun `POST public events with empty events list returns 400`() {
        val body = """
            {
                "events": []
            }
        """.trimIndent()

        mockMvc.perform(
            post("/api/v1/public/events")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body),
        )
            .andExpect(status().isBadRequest)
    }
}
