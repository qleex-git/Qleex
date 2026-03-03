package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventsDto
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController

@RestController
class AnalyticsEventController(
    private val analyticsEventService: AnalyticsEventService,
) {

    @PostMapping("/api/v1/public/events")
    fun trackPublic(
        @Valid @RequestBody dto: TrackEventsDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        val ip = request.remoteAddr
        val ua = request.getHeader("User-Agent")
        analyticsEventService.trackEvents(dto.events, userId = null, ipAddress = ip, userAgent = ua)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @PostMapping("/api/v1/app/events")
    fun trackAuthenticated(
        @Valid @RequestBody dto: TrackEventsDto,
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        val ip = request.remoteAddr
        val ua = request.getHeader("User-Agent")
        analyticsEventService.trackEvents(dto.events, userId = user.id, ipAddress = ip, userAgent = ua)
        return ResponseEntity.ok(ApiResponse.success(null))
    }
}
