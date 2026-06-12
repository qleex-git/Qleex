package com.qleex.analytics

import com.qleex.analytics.alerting.AlertingService
import com.qleex.analytics.alerting.dto.AlertIncidentDto
import com.qleex.analytics.catalog.EventQualityDto
import com.qleex.analytics.catalog.EventQualityMetrics
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.BookingAnalyticsDto
import com.qleex.analytics.dto.BookingSourceBreakdownDto
import com.qleex.analytics.dto.ClientInsightsDto
import com.qleex.analytics.dto.CohortRetentionDto
import com.qleex.analytics.dto.FunnelDto
import com.qleex.analytics.dto.GeographicAnalyticsDto
import com.qleex.analytics.dto.MasterAnalyticsDto
import com.qleex.analytics.dto.MasterOpsDto
import com.qleex.analytics.dto.MasterPeakTimesDto
import com.qleex.analytics.dto.MasterServiceBreakdownDto
import com.qleex.analytics.dto.NotificationAnalyticsDto
import com.qleex.analytics.dto.OnboardingFunnelDto
import com.qleex.analytics.dto.OperationalHealthDto
import com.qleex.analytics.dto.OverviewDto
import com.qleex.analytics.dto.PerClientAnalyticsDto
import com.qleex.analytics.dto.PerMasterAnalyticsDto
import com.qleex.analytics.dto.RealtimeDto
import com.qleex.analytics.dto.RevenueDashboardDto
import com.qleex.analytics.dto.SearchAnalyticsDto
import com.qleex.analytics.dto.ServiceAnalyticsDto
import com.qleex.analytics.dto.SupportAnalyticsDto
import com.qleex.analytics.dto.TrustSafetyDto
import com.qleex.analytics.dto.UserAnalyticsDto
import com.qleex.analytics.query.BookingFunnelQueries
import com.qleex.analytics.query.BookingRevenueQueries
import com.qleex.analytics.query.ClientInsightsQueries
import com.qleex.analytics.query.CohortQueries
import com.qleex.analytics.query.GeographicQueries
import com.qleex.analytics.query.HealthQueries
import com.qleex.analytics.query.MasterOpsQueries
import com.qleex.analytics.query.MasterSelfAnalyticsQueries
import com.qleex.analytics.query.NotificationAnalyticsQueries
import com.qleex.analytics.query.OnboardingQueries
import com.qleex.analytics.query.PerClientQueries
import com.qleex.analytics.query.PerMasterQueries
import com.qleex.analytics.query.RevenueQueries
import com.qleex.analytics.query.SearchAnalyticsQueries
import com.qleex.analytics.query.SupportAnalyticsQueries
import com.qleex.analytics.query.TrustSafetyQueries
import com.qleex.audit.AdminAuditService
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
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
    private val masterSelfAnalyticsQueries: MasterSelfAnalyticsQueries,
    private val masterOpsQueries: MasterOpsQueries,
    private val perClientQueries: PerClientQueries,
    private val revenueQueries: RevenueQueries,
    private val adminAuditService: AdminAuditService,
    private val onboardingQueries: OnboardingQueries,
    private val clientInsightsQueries: ClientInsightsQueries,
    private val notificationAnalyticsQueries: NotificationAnalyticsQueries,
    private val healthQueries: HealthQueries,
    private val supportAnalyticsQueries: SupportAnalyticsQueries,
    private val geographicQueries: GeographicQueries,
    private val searchAnalyticsQueries: SearchAnalyticsQueries,
    private val cohortQueries: CohortQueries,
    private val trustSafetyQueries: TrustSafetyQueries,
    private val bookingFunnelQueries: BookingFunnelQueries,
    private val bookingRevenueQueries: BookingRevenueQueries,
    private val alertingService: AlertingService,
    private val eventQualityMetrics: EventQualityMetrics,
    private val guardrails: QueryGuardrailProperties,
) {

    private fun period(from: LocalDate?, to: LocalDate?): AnalyticsPeriod {
        if ((from == null) != (to == null)) {
            throw IllegalArgumentException("Both 'from' and 'to' must be provided, or both omitted")
        }
        val resolved = if (from != null && to != null) {
            AnalyticsPeriod(from, to)
        } else {
            AnalyticsPeriod.lastNDays(guardrails.defaultRangeDays.toLong())
        }
        return resolved.validated(guardrails)
    }

    @GetMapping("/overview")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun overview(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<OverviewDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getOverview(p.from, p.to)))
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun users(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<UserAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getUserAnalytics(p.from, p.to)))
    }

    @GetMapping("/bookings")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun bookings(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<BookingAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getBookingAnalytics(p.from, p.to)))
    }

    @GetMapping("/masters")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun masters(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<MasterAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getMasterAnalytics(p.from, p.to)))
    }

    @GetMapping("/funnel")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun funnel(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<FunnelDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getFunnel(p.from, p.to)))
    }

    @GetMapping("/services")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun services(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<ServiceAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(analyticsService.getServiceAnalytics(p.from, p.to)))
    }

    @GetMapping("/realtime")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun realtime(): ResponseEntity<ApiResponse<RealtimeDto>> =
        ResponseEntity.ok(ApiResponse.success(analyticsService.getRealtime()))

    @GetMapping("/cohorts")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun cohorts(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<CohortRetentionDto>> =
        ResponseEntity.ok(ApiResponse.success(cohortQueries.getRetention(period(from, to))))

    @GetMapping("/trust-safety")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun trustSafety(): ResponseEntity<ApiResponse<TrustSafetyDto>> =
        ResponseEntity.ok(ApiResponse.success(trustSafetyQueries.getSnapshot()))

    @GetMapping("/booking-funnel")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun bookingFunnel(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<FunnelDto>> =
        ResponseEntity.ok(ApiResponse.success(bookingFunnelQueries.getFunnel(period(from, to))))

    @GetMapping("/bookings-by-source")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun bookingsBySource(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<BookingSourceBreakdownDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(
            ApiResponse.success(BookingSourceBreakdownDto(AnalyticsResponseMeta.from(p), bookingRevenueQueries.bySource(p))),
        )
    }

    // --- Batch 2: Per-master dashboard ---

    @GetMapping("/masters/{masterId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perMaster(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PerMasterAnalyticsDto>> {
        val p = period(from, to)
        // 152-ФЗ: record who profiled which master. entityType="MASTER_PROFILE" matches the rest
        // of the master audit domain (lifecycle, moderation) so the per-master feed is complete.
        adminAuditService.logSensitiveRead(
            action = "VIEW_MASTER_ANALYTICS", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(perMasterQueries.getPerMasterAnalytics(masterId, p)))
    }

    @GetMapping("/clients/{userId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perClient(
        @PathVariable userId: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PerClientAnalyticsDto>> {
        val p = period(from, to)
        // 152-ФЗ: record who profiled which individual user.
        adminAuditService.logSensitiveRead(
            action = "VIEW_CLIENT_ANALYTICS", actor = actor, request = request,
            entityType = "USER", entityId = userId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(perClientQueries.getPerClientAnalytics(userId, p)))
    }

    @GetMapping("/masters/{masterId}/services")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perMasterServices(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<MasterServiceBreakdownDto>> {
        val p = period(from, to)
        adminAuditService.logSensitiveRead(
            action = "VIEW_MASTER_ANALYTICS", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(masterSelfAnalyticsQueries.getServiceBreakdown(masterId, p)))
    }

    @GetMapping("/masters/{masterId}/peak-times")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perMasterPeakTimes(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<MasterPeakTimesDto>> {
        val p = period(from, to)
        adminAuditService.logSensitiveRead(
            action = "VIEW_MASTER_ANALYTICS", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(masterSelfAnalyticsQueries.getPeakTimes(masterId, p)))
    }

    @GetMapping("/masters/{masterId}/ops")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun perMasterOps(
        @PathVariable masterId: UUID,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<MasterOpsDto>> {
        val p = period(from, to)
        adminAuditService.logSensitiveRead(
            action = "VIEW_MASTER_ANALYTICS", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(masterOpsQueries.getOps(masterId, p)))
    }

    // --- Batch 3: Revenue dashboard ---

    @GetMapping("/revenue")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun revenue(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<RevenueDashboardDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(revenueQueries.getRevenueDashboard(p)))
    }

    // --- Batch 4: Master onboarding funnel ---

    @GetMapping("/onboarding")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun onboarding(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<OnboardingFunnelDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(onboardingQueries.getOnboardingFunnel(p)))
    }

    // --- Batch 5: Client insights ---

    @GetMapping("/clients")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun clients(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<ClientInsightsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(clientInsightsQueries.getClientInsights(p)))
    }

    // --- Batch 7: Notification analytics ---

    @GetMapping("/notifications")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun notifications(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<NotificationAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(notificationAnalyticsQueries.getNotificationAnalytics(p)))
    }

    // --- Batch 8: Operational health ---

    @GetMapping("/health")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun health(): ResponseEntity<ApiResponse<OperationalHealthDto>> =
        ResponseEntity.ok(ApiResponse.success(healthQueries.getOperationalHealth()))

    // --- Support analytics ---

    @GetMapping("/support")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun supportAnalytics(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SupportAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(supportAnalyticsQueries.getSupportAnalytics(p)))
    }

    // --- Admin gaps ---

    @GetMapping("/geographic")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun geographic(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<GeographicAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(geographicQueries.getGeographicAnalytics(p)))
    }

    @GetMapping("/search")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun search(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<SearchAnalyticsDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(searchAnalyticsQueries.getSearchAnalytics(p)))
    }

    // --- Event quality ---

    @GetMapping("/events/quality")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun eventQuality(): ResponseEntity<ApiResponse<EventQualityDto>> =
        ResponseEntity.ok(ApiResponse.success(eventQualityMetrics.getQuality()))

    // --- Alerting ---

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun alerts(): ResponseEntity<ApiResponse<List<AlertIncidentDto>>> =
        ResponseEntity.ok(ApiResponse.success(alertingService.getOpenIncidents()))

    @GetMapping("/alerts/history")
    @PreAuthorize("hasAuthority('PERM_VIEW_ANALYTICS')")
    fun alertHistory(
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<List<AlertIncidentDto>>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(alertingService.getHistory(p)))
    }

    // F36: state-mutating POST gated by a write-specific permission, not the
    // read-only PERM_VIEW_ANALYTICS. Both ADMIN and SUPER_ADMIN have
    // ACKNOWLEDGE_ALERTS; SUPPORT does not.
    @PostMapping("/alerts/{id}/acknowledge")
    @PreAuthorize("hasAuthority('PERM_ACKNOWLEDGE_ALERTS')")
    fun acknowledgeAlert(
        @PathVariable id: UUID,
        @org.springframework.security.core.annotation.AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<AlertIncidentDto>> =
        ResponseEntity.ok(ApiResponse.success(alertingService.acknowledge(id, user.id!!)))
}
