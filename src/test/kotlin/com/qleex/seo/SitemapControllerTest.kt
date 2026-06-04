package com.qleex.seo

import com.qleex.TestSecurityArgumentResolver
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*

@WebMvcTest(SitemapController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class SitemapControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var sitemapService: SitemapService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Test
    fun `GET masters sitemap returns entries as JSON`() {
        whenever(sitemapService.masterEntries()).thenReturn(
            listOf(SitemapEntry(path = "/masters/anna", updatedAt = "2025-06-01T00:00:00Z")),
        )

        mockMvc.perform(get("/api/v1/public/sitemap/masters"))
            .andExpect(status().isOk)
            .andExpect(content().contentType("application/json"))
            .andExpect(jsonPath("$[0].path").value("/masters/anna"))
            .andExpect(jsonPath("$[0].updatedAt").value("2025-06-01T00:00:00Z"))
    }

    @Test
    fun `GET salons sitemap returns entries as JSON`() {
        whenever(sitemapService.salonEntries()).thenReturn(
            listOf(SitemapEntry(path = "/salons/abc", updatedAt = "2025-06-02T00:00:00Z")),
        )

        mockMvc.perform(get("/api/v1/public/sitemap/salons"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$[0].path").value("/salons/abc"))
    }

    @Test
    fun `GET sitemap returns empty array when no entries`() {
        whenever(sitemapService.masterEntries()).thenReturn(emptyList())

        mockMvc.perform(get("/api/v1/public/sitemap/masters"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$").isArray)
            .andExpect(jsonPath("$").isEmpty)
    }
}
