package com.qleex.masters

import com.qleex.TestSecurityArgumentResolver
import com.qleex.masters.enums.ServiceCategory
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@WebMvcTest(ServiceCategoryController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class ServiceCategoryControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Test
    fun `GET service-categories returns 200 with all categories`() {
        mockMvc.perform(get("/api/v1/public/service-categories"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.length()").value(ServiceCategory.entries.size))
    }

    @Test
    fun `categories sorted by order`() {
        mockMvc.perform(get("/api/v1/public/service-categories"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value("HAIRCUTS"))
            .andExpect(jsonPath("$.data[0].order").value(1))
            .andExpect(jsonPath("$.data[1].id").value("COLORING"))
            .andExpect(jsonPath("$.data[1].order").value(2))
            .andExpect(jsonPath("$.data[11].id").value("OTHER"))
            .andExpect(jsonPath("$.data[11].order").value(99))
    }

    @Test
    fun `each category has id, name, order`() {
        mockMvc.perform(get("/api/v1/public/service-categories"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").isString)
            .andExpect(jsonPath("$.data[0].name").isString)
            .andExpect(jsonPath("$.data[0].order").isNumber)
    }
}
