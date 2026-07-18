package com.qleex.citywaitlist

import com.qleex.TestSecurityArgumentResolver
import com.qleex.citywaitlist.dto.CityWaitlistSubscriptionDto
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(CityWaitlistController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class CityWaitlistControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var cityWaitlistService: CityWaitlistService

    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val rowId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    @BeforeEach
    fun clearContext() {
        // The mockUser post-processor sets SecurityContextHolder directly; clear it before each
        // test so the anonymous case is genuinely anonymous regardless of test execution order.
        SecurityContextHolder.clearContext()
    }

    private fun dto() = CityWaitlistSubscriptionDto(
        id = rowId,
        cityName = "Казань",
        citySlug = "kazan",
        query = null,
        subscribed = true,
        createdAt = Instant.parse("2026-07-18T10:00:00Z"),
    )

    @Test
    fun `anonymous subscribe returns 200 and passes null userId`() {
        whenever(cityWaitlistService.subscribe(anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(dto())

        mockMvc.perform(
            post("/api/v1/public/city-waitlist")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"cityName":"Казань","citySlug":"kazan"}"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.subscribed").value(true))
            .andExpect(jsonPath("$.data.cityName").value("Казань"))

        verify(cityWaitlistService).subscribe(isNull(), eq("Казань"), eq("kazan"), isNull())
    }

    @Test
    fun `authenticated subscribe associates the caller userId`() {
        whenever(cityWaitlistService.subscribe(anyOrNull(), any(), anyOrNull(), anyOrNull())).thenReturn(dto())

        mockMvc.perform(
            post("/api/v1/public/city-waitlist")
                .with(mockUser(Role.CLIENT, clientId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"cityName":"Казань"}"""),
        )
            .andExpect(status().isOk)

        verify(cityWaitlistService).subscribe(eq(clientId), eq("Казань"), isNull(), isNull())
    }

    @Test
    fun `blank cityName returns 400 and never reaches the service`() {
        mockMvc.perform(
            post("/api/v1/public/city-waitlist")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"cityName":"   "}"""),
        )
            .andExpect(status().isBadRequest)

        verifyNoInteractions(cityWaitlistService)
    }
}
