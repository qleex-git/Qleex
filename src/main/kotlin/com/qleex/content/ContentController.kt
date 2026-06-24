package com.qleex.content

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Tier 2 #2 «AI-контент-студия». 404s while `app.content.enabled` is off (hard kill-switch). MASTER-only.
 * WRITE-ONLY: generates post text; never touches the calendar, bookings, or money.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/content")
@PreAuthorize("hasRole('MASTER')")
class ContentController(
    private val contentStudioService: ContentStudioService,
    private val properties: ContentProperties,
) {
    @PostMapping("/generate")
    fun generate(
        @AuthenticationPrincipal user: User,
        // All fields optional → a body-less POST ("generate for my profile, no specific service") is the
        // common case; required=false + default avoids a spurious 400 (mirrors Booking/Notification).
        @Valid @RequestBody(required = false) dto: GenerateContentRequestDto?,
    ): ResponseEntity<ApiResponse<GeneratedContentDto>> {
        if (!properties.enabled) throw NotFoundException("Контент-студия недоступна")
        return ResponseEntity.ok(ApiResponse.success(contentStudioService.generate(user, dto ?: GenerateContentRequestDto())))
    }
}
