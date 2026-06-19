package com.qleex.chat

import com.qleex.TestSecurityArgumentResolver
import com.qleex.chat.dto.*
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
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

@WebMvcTest(ChatController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class ChatControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var chatService: ChatService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter
    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val messageId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    @Test
    fun `POST send message returns 201`() {
        val dto = ChatMessageDto(
            id = messageId, senderId = UUID.randomUUID(), senderName = "Client",
            senderRole = "CLIENT", isMe = true, message = "Hello",
            messageType = "TEXT", visibility = "ALL", createdAt = Instant.now(),
        )
        whenever(chatService.sendMessage(any(), eq(bookingId), any())).thenReturn(dto)

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/chat")
                .with(mockUser())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"message":"Hello"}""")
        )
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.data.id").value(messageId.toString()))
            .andExpect(jsonPath("$.data.message").value("Hello"))
    }

    @Test
    fun `GET messages returns 200`() {
        val response = ChatMessagesResponseDto(
            messages = emptyList(),
            threadInfo = ChatThreadInfoDto(
                threadId = UUID.randomUUID(), bookingId = bookingId,
                chatAvailable = true, chatWritable = true, chatWritableUntil = null,
                chatClosed = false, unreadCount = 0,
            ),
        )
        whenever(chatService.getMessages(any(), eq(bookingId), isNull(), any())).thenReturn(response)

        mockMvc.perform(
            get("/api/v1/app/bookings/$bookingId/chat")
                .with(mockUser())
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.threadInfo.chatAvailable").value(true))
    }

    @Test
    fun `POST mark read returns 200`() {
        whenever(chatService.markRead(any(), eq(bookingId))).thenReturn(MarkReadResultDto(count = 0))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/chat/read")
                .with(mockUser())
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.count").value(0))
    }

    @Test
    fun `GET unread count returns 200`() {
        whenever(chatService.getUnreadCount(any(), eq(bookingId))).thenReturn(UnreadCountDto(count = 3))

        mockMvc.perform(
            get("/api/v1/app/bookings/$bookingId/chat/unread")
                .with(mockUser())
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.count").value(3))
    }

    @Test
    fun `POST report message returns 200`() {
        doNothing().whenever(chatService).reportMessage(any(), eq(bookingId), eq(messageId))

        mockMvc.perform(
            post("/api/v1/app/bookings/$bookingId/chat/$messageId/report")
                .with(mockUser())
        )
            .andExpect(status().isOk)
    }

    @Test
    fun `GET thread info returns 200`() {
        val info = ChatThreadInfoDto(
            threadId = UUID.randomUUID(), bookingId = bookingId,
            chatAvailable = true, chatWritable = false, chatWritableUntil = Instant.now(),
            chatClosed = true, unreadCount = 5,
        )
        whenever(chatService.getThreadInfo(any(), eq(bookingId))).thenReturn(info)

        mockMvc.perform(
            get("/api/v1/app/bookings/$bookingId/chat/info")
                .with(mockUser())
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.chatClosed").value(true))
            .andExpect(jsonPath("$.data.unreadCount").value(5))
    }
}
