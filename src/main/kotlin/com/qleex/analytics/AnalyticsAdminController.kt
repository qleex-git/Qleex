package com.qleex.analytics

import com.qleex.analytics.dto.*
import com.qleex.common.response.ApiResponse
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

@RestController
@RequestMapping("/api/v1/admin/analytics")
class AnalyticsAdminController(
    private val analyticsService: AnalyticsService,
) {

    @GetMapping("/overview")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun overview(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<OverviewDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getOverview(from, to)))

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun users(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<UserAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getUserAnalytics(from, to)))

    @GetMapping("/bookings")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun bookings(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<BookingAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getBookingAnalytics(from, to)))

    @GetMapping("/masters")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun masters(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<MasterAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getMasterAnalytics(from, to)))

    @GetMapping("/funnel")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun funnel(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<FunnelDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getFunnel(from, to)))

    @GetMapping("/services")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun services(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<ServiceAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getServiceAnalytics(from, to)))

    @GetMapping("/realtime")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun realtime(): ResponseEntity<ApiResponse<RealtimeDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getRealtime()))
}
