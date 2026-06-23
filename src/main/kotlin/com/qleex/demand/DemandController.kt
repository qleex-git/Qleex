package com.qleex.demand

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Tier 2 #10 «Demand heatmap». 404s while `app.demand.enabled` is off (hard kill-switch). MASTER-only,
 * read-only.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/demand")
@PreAuthorize("hasRole('MASTER')")
class DemandController(
    private val demandService: DemandService,
    private val properties: DemandProperties,
) {
    @GetMapping
    fun heatmap(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "90") windowDays: Int,
    ): ResponseEntity<ApiResponse<DemandHeatmapDto>> {
        if (!properties.enabled) throw NotFoundException("Карта спроса недоступна")
        return ResponseEntity.ok(ApiResponse.success(demandService.getHeatmap(user, windowDays)))
    }
}
