package com.qleex.admin

import com.qleex.common.response.ApiResponse
import com.qleex.salons.SalonAlertService
import com.qleex.salons.SalonHealthService
import com.qleex.salons.dto.SalonAlertDto
import com.qleex.salons.dto.SalonHealthDto
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/admin/salons")
@PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
class AdminSalonController(
    private val adminSalonService: AdminSalonService,
    private val salonHealthService: SalonHealthService,
    private val salonAlertService: SalonAlertService,
) {

    @GetMapping
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun listSalons(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
        @RequestParam(required = false) q: String?,
    ): ResponseEntity<ApiResponse<Page<AdminSalonSummaryDto>>> =
        ResponseEntity.ok(ApiResponse.success(adminSalonService.listSalons(page, size, q)))

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun getSalonDetail(@PathVariable id: UUID): ResponseEntity<ApiResponse<AdminSalonDetailDto>> =
        ResponseEntity.ok(ApiResponse.success(adminSalonService.getSalonDetail(id)))

    @PostMapping("/{id}/pause")
    @PreAuthorize("hasAuthority('PERM_OVERRIDE_SALON_LIFECYCLE')")
    fun forcePause(
        @AuthenticationPrincipal admin: User,
        @PathVariable id: UUID,
        @org.springframework.web.bind.annotation.RequestBody dto: AdminSalonActionDto,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminSalonService.forcePause(admin, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PostMapping("/{id}/unpause")
    @PreAuthorize("hasAuthority('PERM_OVERRIDE_SALON_LIFECYCLE')")
    fun forceUnpause(
        @AuthenticationPrincipal admin: User,
        @PathVariable id: UUID,
        @org.springframework.web.bind.annotation.RequestBody dto: AdminSalonActionDto,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminSalonService.forceUnpause(admin, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @PostMapping("/{id}/force-delete")
    @PreAuthorize("hasAuthority('PERM_OVERRIDE_SALON_LIFECYCLE')")
    fun forceDelete(
        @AuthenticationPrincipal admin: User,
        @PathVariable id: UUID,
        @org.springframework.web.bind.annotation.RequestBody dto: AdminSalonActionDto,
    ): ResponseEntity<ApiResponse<Unit>> {
        adminSalonService.forceDelete(admin, id)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @GetMapping("/{id}/health")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun getSalonHealth(@PathVariable id: UUID): ResponseEntity<ApiResponse<SalonHealthDto>> =
        ResponseEntity.ok(ApiResponse.success(salonHealthService.computeHealth(id)))

    @GetMapping("/{id}/alerts")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun getSalonAlerts(@PathVariable id: UUID): ResponseEntity<ApiResponse<List<SalonAlertDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonAlertService.getAlertsForSalon(id)))

    @GetMapping("/alerts")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SALONS')")
    fun getAllSalonAlerts(): ResponseEntity<ApiResponse<List<SalonAlertDto>>> =
        ResponseEntity.ok(ApiResponse.success(salonAlertService.getAlertsForAllSalons()))
}

data class AdminSalonActionDto(
    val reason: String? = null,
)

data class AdminSalonSummaryDto(
    val id: UUID,
    val name: String,
    val ownerName: String?,
    val logoUrl: String?,
    val isActive: Boolean,
    val deletionRequested: Boolean,
    val masterCount: Int,
    val createdAt: java.time.Instant,
)

data class AdminSalonDetailDto(
    val id: UUID,
    val name: String,
    val ownerName: String?,
    val ownerId: UUID,
    val logoUrl: String?,
    val description: String?,
    val isActive: Boolean,
    val deletionRequestedAt: java.time.Instant?,
    val deletionFinalizedAt: java.time.Instant?,
    val masterCount: Int,
    val activeMasterCount: Int,
    val masters: List<AdminSalonMasterRow>,
    val createdAt: java.time.Instant,
)

data class AdminSalonMasterRow(
    val id: UUID,
    val displayName: String,
    val isActive: Boolean,
)
