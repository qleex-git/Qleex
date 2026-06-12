package com.qleex.admin

import com.qleex.admin.dto.ModerationQueueDto
import com.qleex.common.response.ApiResponse
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** Moderation backlog overview (portfolio + reviews) for the admin moderation surface. */
@RestController
@RequestMapping("/api/v1/admin/moderation")
class ModerationQueueController(
    private val moderationQueueService: ModerationQueueService,
) {
    @GetMapping("/queue")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun queue(): ResponseEntity<ApiResponse<ModerationQueueDto>> =
        ResponseEntity.ok(ApiResponse.success(moderationQueueService.getQueue()))
}
