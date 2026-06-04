package com.qleex.users

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@WebMvcTest(DataExportController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class DataExportControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var dataExportService: DataExportService

    @MockitoBean(name = "clock")
    lateinit var clock: Clock

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun `POST data-export returns zip with correct headers`() {
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3) // PK + dummy
        whenever(dataExportService.export(any<User>())).thenReturn(zipBytes)
        whenever(clock.instant()).thenReturn(Instant.parse("2025-06-15T12:00:00Z"))
        whenever(clock.zone).thenReturn(ZoneOffset.UTC)

        mockMvc.perform(post("/api/v1/app/me/data-export").with(mockUser(role = Role.CLIENT, userId = userId)))
            .andExpect(status().isOk)
            .andExpect(content().contentType("application/zip"))
            .andExpect(header().exists("Content-Disposition"))
            .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("qleex-data-export-2025-06-15.zip")))
            .andExpect(header().string("Cache-Control", "no-store, private"))
            .andExpect(header().string("Pragma", "no-cache"))
            .andExpect(header().longValue("Content-Length", zipBytes.size.toLong()))
    }

    @Test
    fun `POST data-export returns body bytes from service`() {
        val zipBytes = "dummy-zip-content".toByteArray()
        whenever(dataExportService.export(any<User>())).thenReturn(zipBytes)
        whenever(clock.instant()).thenReturn(Instant.parse("2025-06-01T00:00:00Z"))
        whenever(clock.zone).thenReturn(ZoneOffset.UTC)

        mockMvc.perform(post("/api/v1/app/me/data-export").with(mockUser(role = Role.CLIENT, userId = userId)))
            .andExpect(status().isOk)
            .andExpect(content().bytes(zipBytes))
    }
}
