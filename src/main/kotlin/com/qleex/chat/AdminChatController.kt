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
        adminAuditService.logSensitiveRead(
            action = "VIEW_BOOKING_CHAT", actor = actor, request = request,
            entityType = "BOOKING", entityId = bookingId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(chatService.getMessagesForAdmin(bookingId)))
    }
}
