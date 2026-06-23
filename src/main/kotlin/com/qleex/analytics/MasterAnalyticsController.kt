package com.qleex.analytics

import com.qleex.analytics.dto.MasterDashboardDto
import com.qleex.analytics.dto.MasterOccupancyDto
import com.qleex.analytics.dto.MasterPeakTimesDto
import com.qleex.analytics.dto.MasterServiceBreakdownDto
import com.qleex.analytics.query.MasterSelfAnalyticsQueries
import com.qleex.common.response.ApiResponse
import com.qleex.masters.MasterProfileService
import com.qleex.users.entity.User
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/app/masters/me/analytics")
@PreAuthorize("hasRole('MASTER')")
class MasterAnalyticsController(
    private val masterProfileService: MasterProfileService,
    private val queries: MasterSelfAnalyticsQueries,
    private val guardrails: QueryGuardrailProperties,
) {

    private fun period(from: LocalDate?, to: LocalDate?): AnalyticsPeriod {
        if ((from == null) != (to == null))
            throw IllegalArgumentException("Both 'from' and 'to' must be provided, or both omitted")
        return (if (from != null && to != null) AnalyticsPeriod(from, to)
        else AnalyticsPeriod.lastNDays(guardrails.defaultRangeDays.toLong()))
            .validated(guardrails)
    }

    private fun masterId(user: User): UUID = masterProfileService.getMasterProfileByUser(user).id!!

    @GetMapping("/dashboard")
    fun dashboard(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<MasterDashboardDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(queries.getDashboard(masterId(user), p)))
    }

    @GetMapping("/services")
    fun services(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<MasterServiceBreakdownDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(queries.getServiceBreakdown(masterId(user), p)))
    }

    @GetMapping("/occupancy")
    fun occupancy(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<MasterOccupancyDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(queries.getOccupancy(masterId(user), p)))
    }

    @GetMapping("/peak-times")
    fun peakTimes(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): ResponseEntity<ApiResponse<MasterPeakTimesDto>> {
        val p = period(from, to)
        return ResponseEntity.ok(ApiResponse.success(queries.getPeakTimes(masterId(user), p)))
    }
}
