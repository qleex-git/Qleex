package com.qleex.clientnotes

import com.qleex.TestSecurityArgumentResolver
import com.qleex.clientnotes.dto.TagDto
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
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

@WebMvcTest(MasterTagController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class MasterTagControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var masterTagService: MasterTagService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val tagId = UUID.fromString("00000000-0000-0000-0000-000000000050")

    @Test
    fun `POST creates tag returns 201`() {
        whenever(masterTagService.createTag(any(), any())).thenReturn(
            TagDto(id = tagId, name = "VIP", color = "#FF0000")
        )

        mockMvc.perform(
            post("/api/v1/app/masters/me/tags")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"name":"VIP","color":"#FF0000"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.name").value("VIP"))
    }

    @Test
    fun `GET list returns tags`() {
        whenever(masterTagService.getTags(any())).thenReturn(
            listOf(
                TagDto(id = tagId, name = "VIP", color = "#FF0000"),
                TagDto(id = UUID.randomUUID(), name = "Allergy", color = null),
            )
        )

        mockMvc.perform(
            get("/api/v1/app/masters/me/tags")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.length()").value(2))
    }
}
