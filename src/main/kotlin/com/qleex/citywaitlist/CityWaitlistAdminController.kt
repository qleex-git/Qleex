package com.qleex.citywaitlist

import com.qleex.citywaitlist.dto.CityWaitlistDemandDto
import com.qleex.common.response.ApiResponse
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * `GET /api/v1/admin/city-waitlist` — the CLIENT-side demand list, grouped by city, busiest first.
 * An ADMIN-tier read.
 *
 * Guarded by `PERM_VIEW_PLATFORM_STATS` (granted to ADMIN + SUPER_ADMIN — the same permission the
 * `/admin/stats` platform overview uses), because a city demand gauge IS platform-stats data. The
 * URL is already STAFF-gated by [com.qleex.security.SecurityConfig]; this method-level permission
 * narrows it to the ADMIN tier (SUPPORT / FINANCE are excluded), matching the "ADMIN only" intent
 * without introducing a new `Permission` enum value.
 */
@RestController
@RequestMapping("/api/v1/admin/city-waitlist")
class CityWaitlistAdminController(
    private val cityWaitlistService: CityWaitlistService,
) {
    @GetMapping
    @PreAuthorize("hasAuthority('PERM_VIEW_PLATFORM_STATS')")
    fun listDemand(): ResponseEntity<ApiResponse<List<CityWaitlistDemandDto>>> =
        ResponseEntity.ok(ApiResponse.success(cityWaitlistService.demandByCity()))
}
