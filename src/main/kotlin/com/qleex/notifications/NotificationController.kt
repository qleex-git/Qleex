package com.qleex.notifications

import com.qleex.common.response.ApiResponse
import com.qleex.notifications.dto.InboxNotificationDto
import com.qleex.notifications.dto.MarkReadRequestDto
import com.qleex.notifications.dto.UnreadCountDto
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/app/notifications")
class NotificationController(
    private val service: InboxNotificationService,
) {
    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<InboxNotificationDto>>> {
        val notifications = service.list(user, page, size)
        return ResponseEntity.ok(ApiResponse(success = true, data = notifications))
    }

    @GetMapping("/unread-count")
    fun unreadCount(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<UnreadCountDto>> {
        val count = service.unreadCount(user)
        return ResponseEntity.ok(ApiResponse(success = true, data = UnreadCountDto(count)))
    }

    @PostMapping("/mark-read")
    fun markRead(
        @AuthenticationPrincipal user: User,
        @RequestBody(required = false) request: MarkReadRequestDto?,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        service.markRead(user, request?.ids)
        return ResponseEntity.ok(ApiResponse(success = true, data = null))
    }
}
