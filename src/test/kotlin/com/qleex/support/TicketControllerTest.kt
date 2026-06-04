package com.qleex.support

import com.qleex.TestSecurityArgumentResolver
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.support.dto.*
import com.qleex.support.enums.*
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

@WebMvcTest(TicketController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class TicketControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var supportTicketService: SupportTicketService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val ticketId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val replyId = UUID.fromString("00000000-0000-0000-0000-000000000200")

    private fun sampleTicketDto() = SupportTicketDto(
        id = ticketId, authorId = userId, authorName = "Client", authorRole = Role.CLIENT,
        bookingId = null, type = TicketType.GENERAL, status = TicketStatus.OPEN,
        category = TicketCategory.OTHER, severity = TicketSeverity.STANDARD,
        source = TicketSource.DIRECT, subject = null, replyCount = 1,
        lastReplyAt = Instant.parse("2025-06-01T10:00:00Z"), lastReplyPreview = "Hello",
        lastReplyByRole = Role.CLIENT, waitingFor = WaitingFor.SUPPORT,
        hasUnreadStaffReply = false,
        createdAt = Instant.parse("2025-06-01T10:00:00Z"),
        updatedAt = Instant.parse("2025-06-01T10:00:00Z"),
    )

    private fun sampleDetailDto() = TicketDetailDto(
        ticket = sampleTicketDto(),
        replies = listOf(
            TicketReplyDto(
                id = replyId, authorId = userId, authorName = "Client",
                authorRole = Role.CLIENT, message = "Hello", isInternal = false,
                createdAt = Instant.parse("2025-06-01T10:00:00Z"),
            )
        ),
        booking = null,
    )

    @Test
    fun `POST create ticket returns 201`() {
        whenever(supportTicketService.createTicket(any(), any())).thenReturn(sampleDetailDto())

        mockMvc.perform(
            post("/api/v1/app/tickets")
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"type":"GENERAL","message":"Hello"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.ticket.type").value("GENERAL"))
            .andExpect(jsonPath("$.data.replies[0].message").value("Hello"))
    }

    @Test
    fun `GET tickets returns paginated list`() {
        whenever(supportTicketService.listMyTickets(any(), isNull(), eq(0), eq(20)))
            .thenReturn(listOf(sampleTicketDto()))

        mockMvc.perform(get("/api/v1/app/tickets").with(mockUser()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data[0].id").value(ticketId.toString()))
            .andExpect(jsonPath("$.data[0].waitingFor").value("SUPPORT"))
    }

    @Test
    fun `GET ticket detail returns detail`() {
        whenever(supportTicketService.getTicketDetail(any(), eq(ticketId)))
            .thenReturn(sampleDetailDto())

        mockMvc.perform(get("/api/v1/app/tickets/$ticketId").with(mockUser()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.ticket.id").value(ticketId.toString()))
            .andExpect(jsonPath("$.data.replies").isArray)
    }

    @Test
    fun `POST reply returns 201`() {
        val replyDto = TicketReplyDto(
            id = replyId, authorId = userId, authorName = "Client",
            authorRole = Role.CLIENT, message = "Thanks", isInternal = false,
            createdAt = Instant.parse("2025-06-01T11:00:00Z"),
        )
        whenever(supportTicketService.addReply(any(), eq(ticketId), any())).thenReturn(replyDto)

        mockMvc.perform(
            post("/api/v1/app/tickets/$ticketId/replies")
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"message":"Thanks"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.message").value("Thanks"))
    }
}
