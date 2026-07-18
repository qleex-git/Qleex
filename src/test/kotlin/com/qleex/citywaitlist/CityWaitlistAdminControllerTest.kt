package com.qleex.citywaitlist

import com.qleex.TestSecurityArgumentResolver
import com.qleex.WithMockQleeUser
import com.qleex.citywaitlist.dto.CityWaitlistDemandDto
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import java.time.Instant

@WebMvcTest(CityWaitlistAdminController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class CityWaitlistAdminControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var cityWaitlistService: CityWaitlistService

    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Test
    @WithMockQleeUser(role = Role.ADMIN)
    fun `GET city-waitlist returns demand rows for ADMIN`() {
        whenever(cityWaitlistService.demandByCity()).thenReturn(
            listOf(
                CityWaitlistDemandDto("Казань", "kazan", 12L, Instant.parse("2026-07-18T10:00:00Z")),
                CityWaitlistDemandDto("Сочи", "sochi", 3L, Instant.parse("2026-07-17T10:00:00Z")),
            ),
        )

        mockMvc.get("/api/v1/admin/city-waitlist")
            .andExpect {
                status { isOk() }
                jsonPath("$.success") { value(true) }
                jsonPath("$.data[0].cityName") { value("Казань") }
                jsonPath("$.data[0].subscriptionCount") { value(12) }
                jsonPath("$.data[1].citySlug") { value("sochi") }
            }
    }

    @Test
    @WithMockQleeUser(role = Role.CLIENT)
    fun `GET city-waitlist is forbidden for a non-admin role`() {
        mockMvc.get("/api/v1/admin/city-waitlist")
            .andExpect {
                status { isForbidden() }
            }
    }
}
