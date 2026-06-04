package com.qleex.admin

import com.qleex.admin.dto.ChangeStaffEmailDto
import com.qleex.admin.dto.CreateStaffDto
import com.qleex.auth.ReAuthService
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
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
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * SUPER_ADMIN/ADMIN staff console. Coarse gate: `PERM_MANAGE_SUPPORT` (ADMIN+SUPER_ADMIN) for
 * mutations; the service enforces the fine split (ADMIN-target requires SUPER_ADMIN). Listing is
 * VIEW_USERS. Frontend additionally hides the "manage admins" tab from non-super-admins.
 */
@RestController
@RequestMapping("/api/v1/admin/staff")
class StaffManagementController(
    private val staffManagementService: StaffManagementService,
    private val reAuthService: ReAuthService,
) {

    @GetMapping
    @PreAuthorize("hasAuthority('PERM_VIEW_USERS')")
    fun list(): ResponseEntity<ApiResponse<List<StaffManagementService.StaffEntry>>> =
        ResponseEntity.ok(ApiResponse.success(staffManagementService.listStaff()))

    @PostMapping
    @PreAuthorize("hasAuthority('PERM_MANAGE_SUPPORT')")
    fun create(
        @Valid @RequestBody dto: CreateStaffDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<StaffManagementService.StaffEntry>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        return ResponseEntity.ok(
            ApiResponse.success(
                staffManagementService.createStaff(actor, dto.email, dto.name, dto.role, request),
                "Приглашение отправлено",
            ),
        )
    }

    @PostMapping("/{id}/reinvite")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SUPPORT')")
    fun reinvite(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        staffManagementService.reinvite(actor, id, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Приглашение переотправлено"))
    }

    @PatchMapping("/{id}/email")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SUPPORT')")
    fun changeEmail(
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ChangeStaffEmailDto,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        staffManagementService.changeStaffEmail(actor, id, dto.email, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Почта изменена, приглашение отправлено на новый адрес"))
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('PERM_MANAGE_SUPPORT')")
    fun remove(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        reAuthService.requireStepUpFromRequest(request, requireNotNull(actor.id))
        staffManagementService.removeStaff(actor, id, request)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Сотрудник удалён"))
    }
}
