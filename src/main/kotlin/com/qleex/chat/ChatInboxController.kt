package com.qleex.chat

import com.qleex.chat.dto.ChatInboxPageDto
import com.qleex.chat.dto.ChatMessageDto
import com.qleex.chat.dto.ChatMessagesResponseDto
import com.qleex.chat.dto.ChatUnreadTotalDto
import com.qleex.chat.dto.MarkReadResultDto
import com.qleex.chat.dto.SendChatMessageDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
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
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) filter: String?,
    ): ResponseEntity<ApiResponse<ChatInboxPageDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.listInbox(user, page, size, q, filter)))

    @GetMapping("/unread-total")
    fun unreadTotal(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<ChatUnreadTotalDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getUnreadTotal(user)))

    /** Block the other participant (pair-level — across all bookings with them). */
    @PostMapping("/threads/{bookingId}/block")
    fun block(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<Nothing>> {
        chatService.blockPeer(user, bookingId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @PostMapping("/threads/{bookingId}/unblock")
    fun unblock(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<Nothing>> {
        chatService.unblockPeer(user, bookingId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    /** Toggle a per-thread inbox preference. action ∈ {mute, pin, archive}. */
    @PostMapping("/threads/{bookingId}/{action}")
    fun toggle(
        @AuthenticationPrincipal user: User,
        @PathVariable bookingId: UUID,
        @PathVariable action: String,
    ): ResponseEntity<ApiResponse<Map<String, Boolean>>> =
        ResponseEntity.ok(ApiResponse.success(chatService.toggleThreadPref(user, bookingId, action)))

    // ── threadId-addressed messaging (relationship/pair-chat threads; both participants) ──
    // The literal `messages` segment wins over the {action} mapping above (Spring prefers literals).

    @GetMapping("/threads/{threadId}/messages")
    fun threadMessages(
        @AuthenticationPrincipal user: User,
        @PathVariable threadId: UUID,
        @RequestParam(required = false) afterMessageId: UUID?,
        @RequestParam(required = false) limit: Int?,
    ): ResponseEntity<ApiResponse<ChatMessagesResponseDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getMessagesByThread(user, threadId, afterMessageId, limit)))

    @PostMapping("/threads/{threadId}/messages")
    fun threadSend(
        @AuthenticationPrincipal user: User,
        @PathVariable threadId: UUID,
        @Valid @RequestBody dto: SendChatMessageDto,
    ): ResponseEntity<ApiResponse<ChatMessageDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.sendMessageByThread(user, threadId, dto)))

    @PostMapping("/threads/{threadId}/messages/read")
    fun threadRead(
        @AuthenticationPrincipal user: User,
        @PathVariable threadId: UUID,
    ): ResponseEntity<ApiResponse<MarkReadResultDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.markReadByThread(user, threadId)))

    @GetMapping("/threads/{threadId}/info")
    fun threadInfo(
        @AuthenticationPrincipal user: User,
        @PathVariable threadId: UUID,
    ): ResponseEntity<ApiResponse<com.qleex.chat.dto.ChatThreadInfoDto>> =
        ResponseEntity.ok(ApiResponse.success(chatService.getThreadInfoByThread(user, threadId)))

    /** Report a message in a relationship (pair-chat) thread → SafetyComplaint SupportTicket. */
    @PostMapping("/threads/{threadId}/messages/{messageId}/report")
    fun threadReport(
        @AuthenticationPrincipal user: User,
        @PathVariable threadId: UUID,
        @PathVariable messageId: UUID,
    ): ResponseEntity<ApiResponse<Nothing>> {
        chatService.reportMessageByThread(user, threadId, messageId)
        return ResponseEntity.ok(ApiResponse.success(null))
    }
}
