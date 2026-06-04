package com.qleex.masters

import com.fasterxml.jackson.databind.ObjectMapper
import com.qleex.TestSecurityArgumentResolver
import com.qleex.masters.dto.TimeBlockDto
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

@WebMvcTest(TimeBlockController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class TimeBlockControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var timeBlockService: TimeBlockService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val blockId = UUID.fromString("00000000-0000-0000-0000-000000000500")

    private val sample = TimeBlockDto(
        id = blockId,
        startsAt = Instant.parse("2025-06-01T10:00:00Z"),
        endsAt = Instant.parse("2025-06-01T11:00:00Z"),
        reason = "Перерыв",
    )

    @Test
    fun `POST creates time block returns 201`() {
        whenever(timeBlockService.create(any(), any())).thenReturn(sample)
        val body = ObjectMapper().writeValueAsString(
            mapOf(
                "startsAt" to "2025-06-01T10:00:00Z",
                "endsAt" to "2025-06-01T11:00:00Z",
                "reason" to "Перерыв",
            ),
        )

        mockMvc.perform(
            post("/api/v1/app/masters/me/time-blocks")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(mockUser(role = Role.MASTER, userId = userId)),
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.id").value(blockId.toString()))
            .andExpect(jsonPath("$.data.reason").value("Перерыв"))
    }

    @Test
    fun `GET lists time blocks in window`() {
        whenever(timeBlockService.list(any(), any(), any())).thenReturn(listOf(sample))

        mockMvc.perform(
            get("/api/v1/app/masters/me/time-blocks")
                .param("from", "2025-06-01T00:00:00Z")
                .param("to", "2025-06-02T00:00:00Z")
                .with(mockUser(role = Role.MASTER, userId = userId)),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(blockId.toString()))
    }

    @Test
    fun `DELETE removes time block returns 204`() {
        mockMvc.perform(
            delete("/api/v1/app/masters/me/time-blocks/$blockId")
                .with(mockUser(role = Role.MASTER, userId = userId)),
        ).andExpect(status().isNoContent)

        verify(timeBlockService).delete(any(), eq(blockId))
    }
}
