package com.qleex.admin

import com.qleex.admin.dto.AdminActionDto
import com.qleex.admin.dto.AdminBookingActionResult
import com.qleex.admin.dto.AdminBookingDetailDto
import com.qleex.admin.dto.AdminPortfolioPhotoDto
import com.qleex.admin.dto.AdminReviewDto
import com.qleex.admin.dto.AdminUserDto
import com.qleex.admin.dto.AdminUserDtoAssembler
import com.qleex.admin.dto.AuditEventDto
import com.qleex.admin.dto.AuditPageDto
import com.qleex.admin.dto.BulkCategoryResultDto
import com.qleex.admin.dto.BulkSetCategoryDto
import com.qleex.admin.dto.ChangePlatformFeeDto
import com.qleex.admin.dto.ChangeRoleDto
import com.qleex.admin.dto.ChangeStatusDto
import com.qleex.admin.dto.FeaturedMasterDto
import com.qleex.admin.dto.ModeratePortfolioDto
import com.qleex.admin.dto.SetCategoryResultDto
import com.qleex.admin.dto.SetServiceCategoryDto
import com.qleex.admin.dto.StatsDto
import com.qleex.admin.dto.ToggleFeaturedDto
import com.qleex.admin.dto.UncategorizedReportDto
import com.qleex.analytics.query.AuditQueries
import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditRepository
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.ReviewService
import com.qleex.reviews.dto.ModerateReviewDto
import com.qleex.reviews.enums.ReviewModerationStatus
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.cache.annotation.CacheEvict
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin")
class AdminController(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val masterRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditRepository: AuditRepository,
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository,
    private val assembler: AdminUserDtoAssembler,
    private val adminAuditService: AdminAuditService,
    private val serviceCategoryAdminService: ServiceCategoryAdminService,
    private val bookingService: BookingService,
    private val reviewService: ReviewService,
    private val auditQueries: AuditQueries,
) {

    @GetMapping("/stats")
    @PreAuthorize("hasAuthority('PERM_VIEW_PLATFORM_STATS')")
    fun stats(): ResponseEntity<ApiResponse<StatsDto>> {
        val stats = StatsDto(
            totalUsers = userRepository.count(),
            totalMasters = masterRepository.count(),
            totalBookings = bookingRepository.count(),
            pendingBookings = bookingRepository.countByStatus(BookingStatus.PENDING),
        )
        return ResponseEntity.ok(ApiResponse.success(stats))
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun listUsers(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminUserDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val usersPage = userRepository.findAll(
            PageRequest.of(page, cappedSize, Sort.by(Sort.Direction.DESC, "createdAt")),
        )
        return ResponseEntity.ok(ApiResponse.success(assembler.assemble(usersPage.content)))
    }

    @GetMapping("/users/{id}")
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun getUser(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminUserDto>> {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(user, identities, master)))
    }

    @PatchMapping("/users/{id}/role")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_ROLE')")
    fun changeRole(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeRoleDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Reason must be at least 5 characters")

        // Invariant 1: Cannot change own role
        if (target.id == actor.id) throw BusinessRuleException("Cannot change own role")
        // Invariant 2: Only SUPER_ADMIN can modify another SUPER_ADMIN
        if (target.role == Role.SUPER_ADMIN && actor.role != Role.SUPER_ADMIN)
            throw BusinessRuleException("Only SUPER_ADMIN can modify another SUPER_ADMIN")
        // Invariant 3: Only SUPER_ADMIN can grant staff roles
        if (dto.role.isStaff && actor.role != Role.SUPER_ADMIN)
            throw BusinessRuleException("Only SUPER_ADMIN can grant staff roles")
        // Invariant 4: Cannot demote the last SUPER_ADMIN
        if (target.role == Role.SUPER_ADMIN && dto.role != Role.SUPER_ADMIN) {
            if (userRepository.countByRole(Role.SUPER_ADMIN) <= 1)
                throw BusinessRuleException("Cannot demote the last SUPER_ADMIN")
        }

        val oldRole = target.role.name
        userRepository.updateRole(id, dto.role)
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_ROLE", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldRole, newValue = dto.role.name,
        )

        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities, master)))
    }

    @PatchMapping("/users/{id}/status")
    @PreAuthorize("hasAuthority('PERM_CHANGE_USER_STATUS')")
    fun changeStatus(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeStatusDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val target = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Reason must be at least 5 characters")

        val oldStatus = target.status.name
        userRepository.updateStatus(id, dto.status)
        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_STATUS", actor = actor, request = request,
            entityType = "USER", entityId = id.toString(), reason = reason,
            oldValue = oldStatus, newValue = dto.status.name,
        )

        val updated = userRepository.findById(id).get()
        val identities = identityRepository.findAllByUserId(id)
        val master = masterRepository.findByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(updated, identities, master)))
    }

    @PatchMapping("/users/{id}/platform-fee")
    @PreAuthorize("hasAuthority('PERM_CHANGE_PLATFORM_FEE')")
    @Transactional
    fun changePlatformFee(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangePlatformFeeDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AdminUserDto>> {
        val user = userRepository.findById(id).orElseThrow { NotFoundException("User not found") }
        val master = masterRepository.findByUserId(id)
            ?: throw BusinessRuleException("User is not a master")
        if (dto.platformFeePercent < BigDecimal.ZERO || dto.platformFeePercent > BigDecimal(100)) {
            throw BusinessRuleException("Fee must be between 0 and 100")
        }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Reason must be at least 5 characters")

        val oldFee = master.platformFeePercent.toPlainString()
        master.platformFeePercent = dto.platformFeePercent
        masterRepository.save(master)
        adminAuditService.logDangerousAction(
            action = "CHANGE_PLATFORM_FEE", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = master.id.toString(), reason = reason,
            oldValue = oldFee, newValue = dto.platformFeePercent.toPlainString(),
        )

        val identities = identityRepository.findAllByUserId(id)
        return ResponseEntity.ok(ApiResponse.success(AdminUserDto.from(user, identities, master)))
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
        val bookings = bookingRepository
            .findAllFiltered(status, clientId, masterId, from, to, PageRequest.of(page, cappedSize))
            .map { BookingDto.from(it) }
            .toList()
        return ResponseEntity.ok(ApiResponse.success(bookings))
    }

    @GetMapping("/bookings/{bookingId}")
    @PreAuthorize("hasAuthority('PERM_VIEW_BOOKINGS_ADMIN')")
    fun getBooking(
        @PathVariable bookingId: UUID,
    ): ResponseEntity<ApiResponse<AdminBookingDetailDto>> {
        val detail = bookingService.getAdminBookingDetail(bookingId)
        return ResponseEntity.ok(ApiResponse.success(detail))
    }

    @PostMapping("/bookings/{bookingId}/cancel")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminCancelBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingService.adminCancelBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/confirm")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminConfirmBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingService.adminConfirmBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/complete")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminCompleteBooking(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingService.adminCompleteBooking(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PostMapping("/bookings/{bookingId}/no-show")
    @PreAuthorize("hasAuthority('PERM_MANAGE_BOOKINGS')")
    fun adminMarkNoShow(
        @PathVariable bookingId: UUID,
        @Valid @RequestBody dto: AdminActionDto,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<AdminBookingActionResult>> {
        val result = bookingService.adminMarkNoShow(bookingId, dto.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(result))
    }

    @PatchMapping("/masters/{masterId}/featured")
    @PreAuthorize("hasAuthority('PERM_TOGGLE_FEATURED')")
    @Transactional
    @CacheEvict(value = ["masters-list"], allEntries = true)
    fun toggleFeatured(
        @PathVariable masterId: UUID,
        @RequestBody dto: ToggleFeaturedDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<FeaturedMasterDto>> {
        val master = masterRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master profile not found") }
        master.isFeatured = dto.featured
        master.updatedAt = java.time.Instant.now()
        masterRepository.save(master)
        adminAuditService.logWriteAction(
            action = "TOGGLE_FEATURED", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = masterId.toString(),
        )
        return ResponseEntity.ok(ApiResponse.success(FeaturedMasterDto(masterId, master.isFeatured)))
    }

    @GetMapping("/portfolio")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    fun listPortfolio(
        @RequestParam(required = false) status: com.qleex.masters.enums.ModerationStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<AdminPortfolioPhotoDto>>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
        val cappedSize = size.coerceAtMost(100)
        val pageable = PageRequest.of(page, cappedSize)
        val photosPage = if (status != null) {
            portfolioPhotoRepository.findAllWithMasterByModerationStatus(status, pageable)
        } else {
            portfolioPhotoRepository.findAllWithMaster(pageable)
        }
        val dtos = photosPage.content.map { AdminPortfolioPhotoDto.from(it) }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @PatchMapping("/portfolio/{photoId}/moderate")
    @PreAuthorize("hasAuthority('PERM_MODERATE_PORTFOLIO')")
    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun moderatePortfolioPhoto(
        @PathVariable photoId: UUID,
        @Valid @RequestBody dto: ModeratePortfolioDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        val photo = portfolioPhotoRepository.findById(photoId)
            .orElseThrow { NotFoundException("Photo not found") }
        val reason = dto.reason.trim()
        if (reason.length < 5) throw BusinessRuleException("Reason must be at least 5 characters")

        val oldStatus = photo.moderationStatus.name
        photo.moderationStatus = dto.status
        portfolioPhotoRepository.save(photo)
        adminAuditService.logDangerousAction(
            action = "MODERATE_PORTFOLIO", actor = actor, request = request,
            entityType = "PORTFOLIO_PHOTO", entityId = photoId.toString(), reason = reason,
            oldValue = oldStatus, newValue = dto.status.name,
        )
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // --- Service Categories ---

    @GetMapping("/services/uncategorized")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SERVICE_CATEGORIES')")
    fun uncategorizedServices(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<UncategorizedReportDto>> {
        if (page < 0 || size <= 0) return ResponseEntity.badRequest()
            .body(ApiResponse.error("page must be >= 0, size must be >= 1"))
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
            .body(ApiResponse.error("serviceIds must contain 1 to 100 elements"))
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
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<AuditPageDto>> {
        adminAuditService.logSensitiveRead(
            action = "VIEW_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "list",
        )
        val result = auditQueries.findFiltered(action, actorId, entityType, from, to, page, size)
        val dto = AuditPageDto(
            items = result.events.map { AuditEventDto.from(it) },
            totalElements = result.totalElements,
            page = result.page,
            size = result.size,
        )
        return ResponseEntity.ok(ApiResponse.success(dto))
    }

    @GetMapping("/audit/export")
    @PreAuthorize("hasAuthority('PERM_VIEW_AUDIT_LOG')")
    fun exportAudit(
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) actorId: UUID?,
        @RequestParam(required = false) entityType: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ByteArray> {
        adminAuditService.logSensitiveRead(
            action = "EXPORT_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "export",
        )
        val events = auditQueries.findForExport(action, actorId, entityType, from, to)
        val csv = buildString {
            appendLine("id,created_at,action,actor_id,entity_type,entity_id,ip_address,reason,request_id")
            events.forEach { e ->
                appendLine(listOf(
                    csvSafe(e.id.toString()),
                    csvSafe(e.createdAt.toString()),
                    csvSafe(e.action),
                    csvSafe(e.actorId?.toString() ?: ""),
                    csvSafe(e.entityType ?: ""),
                    csvSafe(e.entityId ?: ""),
                    csvSafe(e.ipAddress ?: ""),
                    csvSafe(e.reason ?: ""),
                    csvSafe(e.requestId ?: ""),
                ).joinToString(","))
            }
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit_log.csv")
            .contentType(MediaType.parseMediaType("text/csv"))
            .body(csv.toByteArray())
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
