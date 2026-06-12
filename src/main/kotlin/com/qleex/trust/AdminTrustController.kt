package com.qleex.trust

import com.qleex.audit.AdminAuditService
import com.qleex.common.response.ApiResponse
import com.qleex.trust.dto.AbuseReportActionDto
import com.qleex.trust.dto.AbuseReportDto
import com.qleex.trust.dto.AbuseReportPageDto
import com.qleex.trust.dto.UserRestrictionDto
import com.qleex.trust.enums.AbuseReportStatus
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Admin trust & safety: abuse-report queue + per-user restriction history. */
@RestController
@RequestMapping("/api/v1/admin")
class AdminTrustController(
    private val abuseReportService: AbuseReportService,
    private val restrictionService: RestrictionService,
    private val adminAuditService: AdminAuditService,
) {
    @GetMapping("/abuse-reports")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun listReports(
        @RequestParam(required = false) status: AbuseReportStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<AbuseReportPageDto>> =
        ResponseEntity.ok(ApiResponse.success(abuseReportService.list(status, page, size)))

    @PostMapping("/abuse-reports/{id}/action")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun actionReport(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AbuseReportActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AbuseReportDto>> {
        val result = abuseReportService.action(actor, id, dto)
        // Moderation decisions are consequential (can lead to a restriction) — record the
        // operator-accountability trail (actor IP/role) alongside the domain audit row.
        adminAuditService.logDangerousAction(
            action = "ABUSE_REPORT_ACTIONED", actor = actor, request = request,
            entityType = "ABUSE_REPORT", entityId = id.toString(),
            reason = "Moderation action", newValue = dto.status.name,
        )
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @GetMapping("/users/{userId}/restrictions")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun restrictionHistory(
        @PathVariable userId: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<List<UserRestrictionDto>>> {
        adminAuditService.logSensitiveRead(
            action = "VIEW_USER_RESTRICTIONS", actor = actor, request = request,
            entityType = "USER", entityId = userId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(restrictionService.history(userId)))
    }
}
