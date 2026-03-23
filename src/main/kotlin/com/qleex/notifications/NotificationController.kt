package com.qleex.notifications

import com.qleex.common.response.ApiResponse
import com.qleex.notifications.dto.InboxNotificationDto
import com.qleex.notifications.dto.MarkReadRequestDto
import com.qleex.notifications.dto.NotificationPreferencesDto
import com.qleex.notifications.dto.UnreadCountDto
import com.qleex.notifications.dto.UpdateNotificationPreferencesDto
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app/notifications")
class NotificationController(
    private val service: InboxNotificationService,
    private val preferenceService: NotificationPreferenceService,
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

    @GetMapping("/preferences")
    fun getPreferences(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<NotificationPreferencesDto>> {
        val prefs = preferenceService.getPreferences(user)
        return ResponseEntity.ok(ApiResponse(success = true, data = prefs))
    }

    @PutMapping("/preferences")
    fun updatePreferences(
        @AuthenticationPrincipal user: User,
        @RequestBody dto: UpdateNotificationPreferencesDto,
    ): ResponseEntity<ApiResponse<NotificationPreferencesDto>> {
        val prefs = preferenceService.updatePreferences(user, dto)
        return ResponseEntity.ok(ApiResponse(success = true, data = prefs))
    }
}
