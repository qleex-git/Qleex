package com.qleex.chat

import com.qleex.audit.AdminAuditService
import com.qleex.chat.dto.AdminBookingChatMessageDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Read-only admin access to booking chats for dispute review / moderation.
 * Every access is recorded via logSensitiveRead (152-ФЗ).
 *
 * Gated on PERM_VIEW_BOOKINGS_ADMIN, which SUPPORT also holds — intentional: first-line
 * support reads the chat while triaging a ticket about the booking. The read is audited.
 */
@RestController
@RequestMapping("/api/v1/admin/bookings")
class AdminChatController(
    private val chatService: ChatService,
    private val adminAuditService: AdminAuditService,
) {

    @GetMapping("/{bookingId}/chat")
    @PreAuthorize("hasAuthority('PERM_VIEW_BOOKINGS_ADMIN')")
    fun getBookingChat(
        @PathVariable bookingId: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<List<AdminBookingChatMessageDto>>> {
        // Read first so a non-existent booking 404s WITHOUT writing an audit row (no
        // existence-probe via the audit log, no noise for fat-fingered UUIDs).
        val messages = chatService.getMessagesForAdmin(bookingId)
        adminAuditService.logSensitiveRead(
            action = "VIEW_BOOKING_CHAT", actor = actor, request = request,
            entityType = "BOOKING", entityId = bookingId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(messages))
    }
}
