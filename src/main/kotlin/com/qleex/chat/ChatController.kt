package com.qleex.chat

import com.qleex.chat.dto.ChatMessageDto
import com.qleex.chat.dto.ChatMessagesResponseDto
import com.qleex.chat.dto.ChatThreadInfoDto
import com.qleex.chat.dto.MarkReadResultDto
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.chat.dto.UnreadCountDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/bookings/{bookingId}/chat")
class ChatController(
    private val chatService: ChatService,
) {
    @PostMapping
    fun sendMessage(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: SendChatMessageDto,
    ): ResponseEntity<ApiResponse<ChatMessageDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(chatService.sendMessage(user, bookingId, dto)))

    @GetMapping
    fun getMessages(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @RequestParam(required = false) afterMessageId: UUID?,
        @RequestParam(required = false, defaultValue = "50") limit: Int,
    ): ResponseEntity<ApiResponse<ChatMessagesResponseDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getMessages(user, bookingId, afterMessageId, limit)))

    @PostMapping("/read")
    fun markRead(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<MarkReadResultDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.markRead(user, bookingId)))

    @GetMapping("/unread")
    fun getUnreadCount(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<UnreadCountDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getUnreadCount(user, bookingId)))

    @PostMapping("/{messageId}/report")
    fun reportMessage(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @PathVariable messageId: UUID,
    ): ResponseEntity<ApiResponse<Nothing>> {
        chatService.reportMessage(user, bookingId, messageId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @GetMapping("/info")
    fun getThreadInfo(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<ChatThreadInfoDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getThreadInfo(user, bookingId)))
}
