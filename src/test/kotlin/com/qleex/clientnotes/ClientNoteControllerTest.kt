package com.qleex.clientnotes

import com.qleex.TestSecurityArgumentResolver
import com.qleex.clientnotes.dto.ClientNoteDto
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
import java.time.Instant
import java.util.UUID

@WebMvcTest(ClientNoteController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class ClientNoteControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var clientNoteService: ClientNoteService

    @MockitoBean lateinit var clientContactService: ClientContactService

    @MockitoBean lateinit var clientMergeService: ClientMergeService

    @MockitoBean lateinit var pastVisitService: com.qleex.clientnotes.importing.PastVisitService

    @MockitoBean lateinit var clientExportService: ClientExportService

    @MockitoBean lateinit var reAuthService: com.qleex.auth.ReAuthService

    @MockitoBean lateinit var clientLookupService: ClientLookupService

    @MockitoBean lateinit var chatService: com.qleex.chat.ChatService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @MockitoBean lateinit var clock: java.time.Clock

    @MockitoBean lateinit var clientBlockService: com.qleex.clientnotes.ClientBlockService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private fun sampleNoteDto() = ClientNoteDto(
        clientId = clientId,
        note = "Prefers short hair",
        alert = null,
        tags = emptyList(),
        birthday = null,
        internalRating = null,
        referralSource = null,
        updatedAt = Instant.parse("2025-06-01T10:00:00Z"),
        formula = null,
        formulaUpdatedAt = null,
    )

    @Test
    fun `PUT upserts note returns 200`() {
        whenever(clientNoteService.upsertNote(any(), eq(clientId), any(), any())).thenReturn(sampleNoteDto())

        mockMvc.perform(
            put("/api/v1/app/masters/me/client-notes/$clientId")
                .with(mockUser(Role.MASTER))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"note":"Prefers short hair"}""")
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.note").value("Prefers short hair"))
    }

    @Test
    fun `GET returns client card`() {
        whenever(clientNoteService.getClientCard(any(), eq(clientId))).thenReturn(sampleNoteDto())

        mockMvc.perform(
            get("/api/v1/app/masters/me/client-notes/$clientId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.clientId").value(clientId.toString()))
    }

    @Test
    fun `DELETE returns 200`() {
        doNothing().whenever(clientNoteService).deleteNote(any(), eq(clientId))

        mockMvc.perform(
            delete("/api/v1/app/masters/me/client-notes/$clientId")
                .with(mockUser(Role.MASTER))
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
    }
}
