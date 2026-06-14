package com.qleex.chat

import com.qleex.TestSecurityArgumentResolver
import com.qleex.audit.AdminAuditService
import com.qleex.mockUser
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@WebMvcTest(AdminChatController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class AdminChatControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var chatService: ChatService

    @MockitoBean lateinit var adminAuditService: AdminAuditService

    @MockitoBean lateinit var jwtService: com.qleex.security.JwtService

    @MockitoBean lateinit var jwtAuthFilter: com.qleex.security.JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: com.qleex.security.RateLimitFilter

    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val actorId = UUID.fromString("00000000-0000-0000-0000-0000000000ff")

    @Test
    fun `ADMIN can read booking chat`() {
        whenever(chatService.getMessagesForAdmin(any(), any())).thenReturn(emptyList())
        mockMvc.perform(get("/api/v1/admin/bookings/$bookingId/chat").with(mockUser(role = Role.ADMIN, userId = actorId)))
            .andExpect(status().isOk)
    }

    @Test
    fun `CLIENT is forbidden`() {
        mockMvc.perform(get("/api/v1/admin/bookings/$bookingId/chat").with(mockUser(role = Role.CLIENT, userId = actorId)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `MASTER is forbidden`() {
        mockMvc.perform(get("/api/v1/admin/bookings/$bookingId/chat").with(mockUser(role = Role.MASTER, userId = actorId)))
            .andExpect(status().isForbidden)
    }
}
