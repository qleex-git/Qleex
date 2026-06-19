package com.qleex.chat

import com.qleex.TestSecurityArgumentResolver
import com.qleex.chat.dto.ChatInboxPageDto
import com.qleex.chat.dto.ChatInboxRowDto
import com.qleex.chat.dto.ChatUnreadTotalDto
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.util.UUID

@WebMvcTest(ChatInboxController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class ChatInboxControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var chatService: ChatService
    @MockitoBean lateinit var jwtService: JwtService
    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter
    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    @Test
    fun `GET threads returns inbox rows`() {
        val row = ChatInboxRowDto(
            threadId = UUID.randomUUID(),
            bookingId = UUID.randomUUID(),
            peerId = UUID.randomUUID(),
            peerName = "Master Name",
            peerAvatarUrl = null,
            serviceName = "Haircut",
            bookingStatus = "CONFIRMED",
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            lastMessagePreview = "see you",
            lastMessageAt = Instant.parse("2025-06-01T09:00:00Z"),
            lastMessageIsMine = false,
            unreadCount = 3,
            chatWritable = true,
        )
        whenever(chatService.listInbox(any(), any(), any(), anyOrNull(), anyOrNull())).thenReturn(ChatInboxPageDto(rows = listOf(row), hasMore = false))

        mockMvc.perform(get("/api/v1/app/chat/threads").with(mockUser()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.rows[0].serviceName").value("Haircut"))
            .andExpect(jsonPath("$.data.rows[0].unreadCount").value(3))
            .andExpect(jsonPath("$.data.hasMore").value(false))
    }

    @Test
    fun `GET unread-total returns count`() {
        whenever(chatService.getUnreadTotal(any())).thenReturn(ChatUnreadTotalDto(count = 9))

        mockMvc.perform(get("/api/v1/app/chat/unread-total").with(mockUser()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.count").value(9))
    }
}
