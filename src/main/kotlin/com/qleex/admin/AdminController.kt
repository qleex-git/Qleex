package com.qleex.admin

import com.qleex.admin.dto.AdminActionDto
import com.qleex.admin.dto.AdminBookingActionResult
import com.qleex.admin.dto.AdminBookingDetailDto
import com.qleex.admin.dto.AdminPortfolioPhotoDto
import com.qleex.admin.dto.AdminReviewDto
import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AuditPageDto
import com.qleex.admin.dto.BulkCategoryResultDto
import com.qleex.admin.dto.BulkSetCategoryDto
import com.qleex.admin.dto.ChangeFeePromotionDto
import com.qleex.admin.dto.ChangePlatformFeeDto
import com.qleex.admin.dto.ChangeRoleDto
import com.qleex.admin.dto.ChangeStatusDto
import com.qleex.admin.dto.FeaturedMasterDto
import com.qleex.admin.dto.LogSecretRotationDto
import com.qleex.admin.dto.ModeratePortfolioDto
import com.qleex.admin.dto.SetCategoryResultDto
import com.qleex.admin.dto.SetServiceCategoryDto
import com.qleex.admin.dto.SetStaffPasswordDto
import com.qleex.admin.dto.StatsDto
import com.qleex.admin.dto.ToggleFeaturedDto
import com.qleex.admin.dto.UncategorizedReportDto
import com.qleex.bookings.BookingQueryService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.common.response.ApiResponse
import com.qleex.reviews.ReviewService
import com.qleex.reviews.dto.ModerateReviewDto
import com.qleex.reviews.enums.ReviewModerationStatus
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin")
class AdminController(
    private val authService: com.qleex.auth.AuthService,
    private val adminAuditService: com.qleex.audit.AdminAuditService,
    private val adminUserCommandService: AdminUserCommandService,
    private val adminUserQueryService: AdminUserQueryService,
    private val adminMasterModerationService: AdminMasterModerationService,
    private val adminMasterContentService: AdminMasterContentService,
    private val adminMasterQueryService: AdminMasterQueryService,
    private val adminBookingQueryService: AdminBookingQueryService,
    private val adminAuditQueryService: AdminAuditQueryService,
    private val bookingLifecycleCommandService: com.qleex.bookings.BookingLifecycleCommandService,
    private val bookingQueryService: BookingQueryService,
    private val reviewService: ReviewService,
    private val serviceCategoryAdminService: ServiceCategoryAdminService,
    private val userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository,
    private val lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService,
    private val reAuthService: com.qleex.auth.ReAuthService,
    private val staffRoleGrantService: StaffRoleGrantService,
    private val staffAccessService: StaffAccessService,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
) {

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('PERM_VIEW_PLATFORM_STATS')")
    fun stats(): ResponseEntity<ApiResponse<StatsDto>> {
        val stats = adminUserQueryService.getStats()
        return ResponseEntity.ok(ApiResponse.success(stats))
    }

    /**
     * Records an out-of-band secret rotation on the audit hash chain.
     *
     * Companion to `docs/secrets-rotation.md` § Принципы:
     *   "Каждая ротация логируется в `audit_events` с действием
     *    `SECRET_ROTATED` и meta `{kind, rotated_by, ts}`."
     *
     * Operator runs the actual rotation (e.g. `yc lockbox version add`),
     * then calls this endpoint with the kind. Response is the same
     * empty-success envelope as other write endpoints.
     */
    @PostMapping("/audit/secret-rotated")
    @PreAuthorize("hasAuthority('PERM_LOG_SECRET_ROTATION')")
    fun logSecretRotated(
        @Valid @RequestBody dto: LogSecretRotationDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminAuditService.logSecretRotation(actor, request, dto.kind, dto.reason)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun listUsers(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        @RequestParam(required = false) role: com.qleex.users.enums.Role?,
        @RequestParam(defaultValue = "false") needsAttention: Boolean,
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        val cappedSize = size.coerceAtMost(100)
        return ResponseEntity.ok(ApiResponse.success(adminUserQueryService.listUsers(page, cappedSize, role, needsAttention)))
    }

    /** Sidebar "needs attention" counters (pending moderation / addresses / portfolio). */
    @GetMapping("/pending-counts")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun pendingCounts(): ResponseEntity<ApiResponse<com.qleex.admin.dto.PendingCountsDto>> =
        ResponseEntity.ok(ApiResponse.success(adminUserQueryService.getPendingCounts()))

    @GetMapping("/users/{id}")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun getUser(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminUserDto>> {
        return ResponseEntity.ok(ApiResponse.success(adminUserQueryService.getUser(id)))
    }

    @PatchMapping("/users/{id}/role")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun changeRole(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeRoleDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        val result = adminUserCommandService.changeRole(id, dto, actor, request)
        // When dual-control queues the grant, result.user is the UNCHANGED target + a message.
        return ResponseEntity.ok(ApiResponse.success(result.user, result.message))
    }

    @PatchMapping("/users/{id}/password")
    @PreAuthorize("hasAuthority('PERM_SET_STAFF_PASSWORD')")
    fun setStaffPassword(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: SetStaffPasswordDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        authService.setStaffPassword(id, dto.password)
        adminAuditService.logDangerousAction(
            action = "SET_STAFF_PASSWORD", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = dto.reason,
        )
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PatchMapping("/users/{id}/status")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun changeStatus(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeStatusDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        // Routine moderation action — no step-up (reason + audit still recorded).
        val result = adminUserCommandService.changeStatus(id, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PatchMapping("/users/{id}/platform-fee")
    @PreAuthorize("hasAuthority('PERM_CHANGE_PLATFORM_FEE')")
    fun changePlatformFee(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangePlatformFeeDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val result = adminUserCommandService.changePlatformFee(id, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PatchMapping("/users/{id}/fee-promotion")
    @PreAuthorize("hasAuthority('PERM_CHANGE_FEE_PROMOTION')")
    fun changeFeePromotion(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeFeePromotionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val result = adminUserCommandService.changeFeePromotion(id, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    /** Nudge a master to confirm an unverified contact (email/phone) — best-effort Telegram.
     *  Write action (outbound message + audit) → gated by a write authority, not read-only VIEW_USERS. */
    @PostMapping("/users/{id}/request-verification")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun requestVerification(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.RequestVerificationDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterContentService.requestIdentityVerification(id, dto.channel, dto.reason, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Запрос на подтверждение отправлен"))
    }

    // ── Phase 3b — time-bound roles + access review ────────────────────────

    @PatchMapping("/users/{id}/role-expiry")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun setRoleExpiry(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.SetRoleExpiryDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        staffAccessService.setRoleExpiry(actor, id, dto.expiresAt, dto.reason, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, if (dto.expiresAt == null) "Срок снят" else "Срок установлен"))
    }

    @GetMapping("/staff/access-review")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun accessReview(): ResponseEntity<ApiResponse<List<StaffAccessReviewDto>>> =
        ResponseEntity.ok(ApiResponse.success(staffAccessService.accessReview()))

    @GetMapping("/staff/access-review.csv")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun accessReviewCsv(): ResponseEntity<ByteArray> {
        val rows = staffAccessService.accessReview()
        val csv = buildString {
            appendLine("id,email,name,role,status,granted_by,granted_at,last_login_at,role_expires_at,created_at")
            rows.forEach { r ->
                appendLine(
                    listOf(
                        csvSafe(r.id.toString()), csvSafe(r.email ?: ""), csvSafe(r.name ?: ""),
                        csvSafe(r.role), csvSafe(r.status),
                        csvSafe(r.grantedByEmail ?: ""), csvSafe(r.grantedAt?.toString() ?: ""),
                        csvSafe(r.lastLoginAt?.toString() ?: ""),
                        csvSafe(r.roleExpiresAt?.toString() ?: ""), csvSafe(r.createdAt.toString()),
                    ).joinToString(","),
                )
            }
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=staff_access_review.csv")
            .contentType(MediaType.parseMediaType("text/csv"))
            .body(csv.toByteArray())
    }

    // ── Phase 3a — dual-control role-grant approval queue ───────────────────
    // PERM_CHANGE_USER_ROLE is SUPER_ADMIN-only, so these are inherently SUPER_ADMIN-gated; the
    // service additionally enforces approver≠requester≠target + re-validates the target.

    @GetMapping("/role-grants/pending")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun listPendingGrants(): ResponseEntity<ApiResponse<List<StaffRoleGrantDto>>> =
        ResponseEntity.ok(ApiResponse.success(staffRoleGrantService.listPending()))

    @PostMapping("/role-grants/{id}/approve")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun approveGrant(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        return ResponseEntity.ok(ApiResponse.success(staffRoleGrantService.approve(id, dto.reason, actor, request), "Повышение применено"))
    }

    @PostMapping("/role-grants/{id}/reject")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun rejectGrant(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        staffRoleGrantService.reject(id, dto.reason, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Запрос отклонён"))
    }

    // ── Phase 2b — admin session management ─────────────────────────────────
    // List/revoke another user's sessions. Gated by PERM_CHANGE_USER_STATUS (ADMIN+SUPER_ADMIN);
    // the service additionally enforces the role hierarchy (target strictly lower) so an ADMIN
    // can't revoke a SUPER_ADMIN's sessions. Revocations require fresh step-up.

    @GetMapping("/users/{id}/sessions")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun listUserSessions(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<List<com.qleex.users.SessionDto>>> =
        ResponseEntity.ok(ApiResponse.success(adminUserCommandService.listSessions(actor, id)))

    // POST (not DELETE) because these are audited dangerous writes that carry a reason DTO —
    // matches the booking-action convention + the staff-endpoint reason-DTO requirement.
    @PostMapping("/users/{id}/sessions/{rowId}/revoke")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun revokeUserSession(
        @PathVariable id: UUID,
        @PathVariable rowId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        adminUserCommandService.revokeSession(actor, id, rowId, dto.reason, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Сессия завершена"))
    }

    @PostMapping("/users/{id}/sessions/revoke-all")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun revokeAllUserSessions(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.users.RevokeOtherResponse>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        val n = adminUserCommandService.revokeAllSessions(actor, id, dto.reason, request)
        return ResponseEntity.ok(ApiResponse.success(com.qleex.users.RevokeOtherResponse(revokedCount = n)))
    }

    @GetMapping("/bookings")
    @PreAuthorize("hasAuthority('PERM_VIEW_BOOKINGS_ADMIN')")
    fun listBookings(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
        @RequestParam(required = false) status: BookingStatus?,
        @RequestParam(required = false) clientId: UUID?,
        @RequestParam(required = false) masterId: UUID?,
        @RequestParam(required = false) from: Instant?,
        @RequestParam(required = false) to: Instant?,
    ): ResponseEntity<ApiResponse<List<BookingDto>>> {
        val cappedSize = size.coerceAtMost(100)
        val bookings = adminBookingQueryService.listBookings(status, clientId, masterId, from, to, page, cappedSize)
        return ResponseEntity.ok(ApiResponse.success(bookings))
    }

    @GetMapping("/bookings/{bookingId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_BOOKINGS_ADMIN')")
    fun getBooking(
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<AdminBookingDetailDto>> {
        val detail = bookingQueryService.getAdminBookingDetail(bookingId)
        return ResponseEntity.ok(ApiResponse.success(detail))
    }

    @PostMapping("/bookings/{bookingId}/cancel")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminCancelBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingLifecycleCommandService.adminCancelBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/confirm")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminConfirmBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingLifecycleCommandService.adminConfirmBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/complete")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminCompleteBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingLifecycleCommandService.adminCompleteBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/no-show")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminMarkNoShow(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingLifecycleCommandService.adminMarkNoShow(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PatchMapping("/masters/{masterId}/featured")
    @PreAuthorize("hasAuthority('PERM_TOGGLE_FEATURED')")
    fun toggleFeatured(
        @PathVariable masterId: UUID,
        @RequestBody dto: ToggleFeaturedDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<FeaturedMasterDto>> {
        val result = adminMasterModerationService.toggleFeatured(masterId, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @GetMapping("/portfolio")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun listPortfolio(
        @RequestParam(required = false) status: com.qleex.masters.enums.ModerationStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminPortfolioPhotoDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val dtos = adminMasterQueryService.listPortfolio(status, page, cappedSize)
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @PatchMapping("/portfolio/{photoId}/moderate")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun moderatePortfolioPhoto(
        @PathVariable photoId: UUID,
        @Valid @RequestBody dto: ModeratePortfolioDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterModerationService.moderatePortfolioPhoto(photoId, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /** All photos for one master (any moderation status) — the in-profile gallery. */
    @GetMapping("/masters/{masterId}/portfolio")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun listMasterPortfolio(
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<List<AdminPortfolioPhotoDto>>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterQueryService.listPortfolioForMaster(masterId)))

    /** Hard-delete a master's portfolio photo with a reason (S3/CDN purge + master notified). */
    @DeleteMapping("/masters/{masterId}/portfolio/{photoId}")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun deleteMasterPortfolioPhoto(
        @PathVariable masterId: UUID,
        @PathVariable photoId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterContentService.deletePortfolioPhoto(masterId, photoId, dto.reason, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Фото удалено"))
    }

    /** Remove a user's account avatar with a reason (S3 purge + audit). */
    @DeleteMapping("/users/{id}/avatar")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun deleteUserAvatar(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterContentService.deleteUserAvatar(id, dto.reason, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Аватар удалён"))
    }

    /** Remove a master profile's public avatar with a reason (S3 purge + master notified). */
    @DeleteMapping("/masters/{masterId}/avatar")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun deleteMasterAvatar(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterContentService.deleteMasterAvatar(masterId, dto.reason, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Аватар удалён"))
    }

    // --- Master address verification queue ---

    @GetMapping("/masters/addresses")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun listMasterAddresses(
        @RequestParam(defaultValue = "NEEDS_VERIFICATION") status: com.qleex.masters.enums.AddressVerificationStatus,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<com.qleex.admin.dto.AdminMasterAddressDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val dtos = adminMasterQueryService.listAddressesForVerification(status, page, cappedSize)
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @PatchMapping("/masters/{masterId}/address/verify")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun verifyMasterAddress(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.VerifyAddressDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminMasterModerationService.verifyAddress(masterId, dto, actor, request)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // --- Master profile moderation queue (V23) ---

    @GetMapping("/masters/moderation")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun listMasterModerationQueue(
        @RequestParam(defaultValue = "PENDING") status: com.qleex.masters.enums.MasterModerationStatus,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<com.qleex.admin.dto.AdminMasterModerationDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val dtos = adminMasterModerationService.listModerationQueue(status, page, cappedSize)
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    /**
     * City-requests queue — masters who picked a city not yet on the platform
     * ("моего города нет в списке"). Read-only; reuses the moderation row DTO
     * (city + displayName + createdAt are what ops need to gauge demand per city).
     */
    @GetMapping("/masters/city-requests")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun listMasterCityRequests(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<com.qleex.admin.dto.AdminMasterModerationDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val dtos = adminMasterModerationService.listCityRequests(page, cappedSize)
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @PostMapping("/masters/{masterId}/approve")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun approveMaster(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.approve(masterId, actor, request)))

    @PostMapping("/masters/{masterId}/reject")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun rejectMaster(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.ModerateMasterDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.reject(masterId, dto, actor, request)))

    @PostMapping("/masters/{masterId}/block")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun blockMaster(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.ModerateMasterDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.block(masterId, dto, actor, request)))

    @PostMapping("/masters/{masterId}/unblock")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun unblockMaster(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.unblock(masterId, dto.reason, actor, request)))

    /** Soft-hide a master from the catalog WITH a reason, WITHOUT cancelling their bookings (softer than block). */
    @PostMapping("/masters/{masterId}/pause")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun pauseMaster(
        @PathVariable masterId: UUID,
        @Valid @RequestBody dto: com.qleex.admin.dto.ModerateMasterDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.pause(masterId, dto, actor, request)))

    /** Reverse a pause — the master returns to the public catalog (PAUSED → APPROVED). */
    @PostMapping("/masters/{masterId}/unpause")
    @PreAuthorize("hasAuthority('PERM_MODERATE_MASTERS')")
    fun unpauseMaster(
        @PathVariable masterId: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.admin.dto.AdminMasterModerationDto>> =
        ResponseEntity.ok(ApiResponse.success(adminMasterModerationService.unpause(masterId, actor, request)))

    // --- Service Categories ---

    @GetMapping("/services/uncategorized")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SERVICE_CATEGORIES')")
    fun uncategorizedServices(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<UncategorizedReportDto>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page должен быть >= 0, size должен быть >= 1"))
        return ResponseEntity.ok(ApiResponse.success(serviceCategoryAdminService.listUncategorized(page, size)))
    }

    @PatchMapping("/services/{serviceId}/category")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SERVICE_CATEGORIES')")
    fun setServiceCategory(
        @PathVariable serviceId: UUID,
        @Valid @RequestBody dto: SetServiceCategoryDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<SetCategoryResultDto>> {
        val result = serviceCategoryAdminService.setCategory(serviceId, dto.category, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PatchMapping("/services/bulk-category")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SERVICE_CATEGORIES')")
    fun bulkSetServiceCategory(
        @RequestBody dto: BulkSetCategoryDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<BulkCategoryResultDto>> {
        if (dto.serviceIds.isEmpty() || dto.serviceIds.size > 100) return ResponseEntity.badRequest()
            .body(ApiResponse.error("serviceIds должен содержать от 1 до 100 элементов"))
        val result = serviceCategoryAdminService.bulkSetCategory(dto.serviceIds, dto.category, dto.onlyIfNull, actor, request)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @GetMapping("/audit")
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOG')")
    fun listAudit(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "100") size: Int,
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) actorId: UUID?,
        @RequestParam(required = false) entityType: String?,
        @RequestParam(required = false) entityId: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) refKey: String?,
        @RequestParam(required = false) refId: String?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AuditPageDto>> {
        // Clamp paging so a crafted ?size= can't trigger a heap-busting result-set load.
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 200)
        val dto = adminAuditQueryService.listAudit(action, actorId, entityType, entityId, from, to, q, refKey, refId, safePage, safeSize, actor, request)
        return ResponseEntity.ok(ApiResponse.success(dto))
    }

    @GetMapping("/audit/actions")
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOG')")
    fun listAuditActions(): ResponseEntity<ApiResponse<List<String>>> {
        return ResponseEntity.ok(ApiResponse.success(adminAuditQueryService.listActions()))
    }

    @GetMapping("/audit/export")
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOG')")
    fun exportAudit(
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) actorId: UUID?,
        @RequestParam(required = false) entityType: String?,
        @RequestParam(required = false) entityId: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @RequestParam(required = false) q: String?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        val events = adminAuditQueryService.exportAuditRows(action, actorId, entityType, entityId, from, to, q, actor, request)
        val csv = buildString {
            appendLine("id,created_at,action,actor_id,entity_type,entity_id,ip_address,user_agent,reason,request_id")
            events.forEach { e ->
                appendLine(listOf(
                    csvSafe(e.id.toString()),
                    csvSafe(e.createdAt.toString()),
                    csvSafe(e.action),
                    csvSafe(e.actorId?.toString() ?: ""),
                    csvSafe(e.entityType ?: ""),
                    csvSafe(e.entityId ?: ""),
                    csvSafe(e.ipAddress ?: ""),
                    csvSafe(e.userAgent ?: ""),
                    csvSafe(e.reason ?: ""),
                    csvSafe(e.requestId ?: ""),
                ).joinToString(","))
            }
        }
        val bytes = csv.toByteArray()

        // Phase C+ part 4: email a confirmation to the admin for non-trivial
        // exports (>100 rows). Useful as a paper-trail "you exported X rows
        // on Y date" — admin's mailbox becomes a self-audit log. Best-effort.
        if (events.size > 100) {
            sendAuditExportConfirmation(actor, events.size.toLong(), bytes.size.toLong(), from, to)
        }

        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit_log.csv")
            .contentType(MediaType.parseMediaType("text/csv"))
            .body(bytes)
    }

    /** Phase C+ part 4 — admin self-audit "you exported X rows" email. */
    private fun sendAuditExportConfirmation(
        actor: com.qleex.users.entity.User,
        rowCount: Long,
        fileSizeBytes: Long,
        from: java.time.LocalDate?,
        to: java.time.LocalDate?,
    ) {
        runCatching {
            val email = userAuthIdentityRepository
                .findAllByUserId(actor.id!!)
                .firstOrNull { it.provider == com.qleex.users.enums.AuthProvider.EMAIL && it.verified }
                ?.providerUserId ?: return
            val locale = java.util.Locale.forLanguageTag(actor.preferredLanguage.name.lowercase())
            val dateRange = "${from?.toString() ?: "—"} → ${to?.toString() ?: "—"}"
            val fileSize = "%.1f КБ".format(fileSizeBytes / 1024.0)
            val expiresAt = java.time.Instant.now().plusSeconds(7L * 24 * 3600)
            lifecycleEmailService.sendAuditExportReady(
                to = email,
                locale = locale,
                dateRange = dateRange,
                rowCount = rowCount,
                fileSize = fileSize,
                downloadUrl = appUrlProperties.adminUrl("/audit"),
                expiresAt = expiresAt,
            )
        }.onFailure { /* fire-and-forget; sync CSV delivery already succeeded */ }
    }

    private fun csvSafe(value: String): String {
        // CSV injection protection: prefix =+-@ with '
        val sanitized = if (value.isNotEmpty() && value[0] in setOf('=', '+', '-', '@')) "'$value" else value
        return if (sanitized.contains(',') || sanitized.contains('"') || sanitized.contains('\n')) {
            "\"${sanitized.replace("\"", "\"\"")}\""
        } else {
            sanitized
        }
    }

    // --- Review Moderation ---

    @GetMapping("/reviews")
    @PreAuthorize("hasAuthority('PERM_MODERATE_REVIEWS')")
    fun listReviews(
        @RequestParam(required = false) status: ReviewModerationStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminReviewDto>>> {
        val reviews = reviewService.getReviewsForAdmin(status, page, size)
            .map { AdminReviewDto.from(it) }
            .toList()
        return ResponseEntity.ok(ApiResponse.success(reviews))
    }

    @PatchMapping("/reviews/{reviewId}/moderate")
    @PreAuthorize("hasAuthority('PERM_MODERATE_REVIEWS')")
    fun moderateReview(
        @PathVariable reviewId: UUID,
        @Valid @RequestBody dto: ModerateReviewDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<Unit>> {
        reviewService.moderateReview(reviewId, dto, actor)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @DeleteMapping("/reviews/{reviewId}/photos/{photoId}")
    @PreAuthorize("hasAuthority('PERM_MODERATE_REVIEWS')")
    fun deleteReviewPhoto(
        @AuthenticationPrincipal actor: User,
        @PathVariable reviewId: UUID,
        @PathVariable photoId: UUID,
    ): ResponseEntity<Void> {
        reviewService.deleteReviewPhoto(actor, reviewId, photoId)
        return ResponseEntity.noContent().build()
    }
}
