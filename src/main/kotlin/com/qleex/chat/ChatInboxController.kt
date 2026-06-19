package com.qleex.chat

import com.qleex.chat.dto.ChatInboxPageDto
import com.qleex.chat.dto.ChatUnreadTotalDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Unified chat inbox — the messenger-style conversation list, separate from the per-booking
 * chat endpoints in [ChatController]. Lives in the authenticated app zone, so any role
 * (client or master) may call it.
 */
@RestController
@RequestMapping("/api/v1/app/chat")
class ChatInboxController(
    private val chatService: ChatService,
) {
    @GetMapping("/threads")
    fun listThreads(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false, defaultValue = "0") page: Int,
        @RequestParam(required = false, defaultValue = "30") size: Int,
    ): ResponseEntity<ApiResponse<ChatInboxPageDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.listInbox(user, page, size)))

    @GetMapping("/unread-total")
    fun unreadTotal(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<ChatUnreadTotalDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getUnreadTotal(user)))
}
