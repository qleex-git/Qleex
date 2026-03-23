package com.qleex.analytics

import com.qleex.analytics.dto.*
import com.qleex.analytics.query.*
import com.qleex.common.response.ApiResponse
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/analytics")
class AnalyticsAdminController(
    private val analyticsService: AnalyticsService,
    private val perMasterQueries: PerMasterQueries,
    private val revenueQueries: RevenueQueries,
    private val onboardingQueries: OnboardingQueries,
    private val clientInsightsQueries: ClientInsightsQueries,
    private val notificationAnalyticsQueries: NotificationAnalyticsQueries,
    private val healthQueries: HealthQueries,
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

    // --- Batch 2: Per-master dashboard ---

    @GetMapping("/masters/{masterId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perMaster(
        @PathVariable masterId: UUID,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<PerMasterAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(perMasterQueries.getPerMasterAnalytics(masterId, AnalyticsPeriod(from, to))))

    // --- Batch 3: Revenue dashboard ---

    @GetMapping("/revenue")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun revenue(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<RevenueDashboardDto>> =
        ResponseEntity.ok(ApiResponse.success(revenueQueries.getRevenueDashboard(AnalyticsPeriod(from, to))))

    // --- Batch 4: Master onboarding funnel ---

    @GetMapping("/onboarding")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun onboarding(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<OnboardingFunnelDto>> =
        ResponseEntity.ok(ApiResponse.success(onboardingQueries.getOnboardingFunnel(AnalyticsPeriod(from, to))))

    // --- Batch 5: Client insights ---

    @GetMapping("/clients")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun clients(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<ClientInsightsDto>> =
        ResponseEntity.ok(ApiResponse.success(clientInsightsQueries.getClientInsights(AnalyticsPeriod(from, to))))

    // --- Batch 7: Notification analytics ---

    @GetMapping("/notifications")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun notifications(
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate,
        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate,
    ): ResponseEntity<ApiResponse<NotificationAnalyticsDto>> =
        ResponseEntity.ok(ApiResponse.success(notificationAnalyticsQueries.getNotificationAnalytics(AnalyticsPeriod(from, to))))

    // --- Batch 8: Operational health ---

    @GetMapping("/health")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun health(): ResponseEntity<ApiResponse<OperationalHealthDto>> =
        ResponseEntity.ok(ApiResponse.success(healthQueries.getOperationalHealth()))
}
