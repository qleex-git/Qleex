package com.qleex.auth.mfa

import com.qleex.auth.ReAuthService
import com.qleex.auth.dto.StaffCredentialDto
import com.qleex.auth.dto.StaffMfaRegisterDto
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Staff passkey self-management on the authenticated app surface (api/v1/app/me/mfa) — reachable
 * even while the must-change-password / must-enroll-mfa gates block the admin + support surfaces,
 * so a staff member can always enroll their FIRST passkey. Adding a further passkey to an
 * already-protected account, credential removal, and recovery-code regeneration all require
 * fresh step-up (re-OTP) so a hijacked session can't change the account's factors.
 */
@RestController
@RequestMapping("/api/v1/app/me/mfa")
class StaffMfaController(
    private val staffMfaService: StaffMfaService,
    private val reAuthService: ReAuthService,
) {
    @PostMapping("/register/options")
    fun registerOptions(
        @AuthenticationPrincipal user: User?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<String>> {
        val u = requireStaff(user)
        requireStepUpForAdditionalEnrollment(u.requireId(), request)
        return ResponseEntity.ok(ApiResponse.success(staffMfaService.startRegistration(u.requireId(), u.name ?: "Qleex Staff")))
    }

    @PostMapping("/register/verify")
    fun registerVerify(
        @AuthenticationPrincipal user: User?,
        @Valid @RequestBody dto: StaffMfaRegisterDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        val u = requireStaff(user)
        requireStepUpForAdditionalEnrollment(u.requireId(), request)
        staffMfaService.finishRegistration(u.requireId(), dto.response, dto.label)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Passkey зарегистрирован"))
    }

    /**
     * Enrolling a passkey is a privileged factor change. A hijacked staff session
     * (stolen 5-min AT) must not be able to plant a persistent attacker passkey
     * on an account that is ALREADY protected — that survives password resets and
     * can flip the sticky login method. So require fresh step-up whenever the
     * account already has ≥1 credential. The FIRST enrollment (bootstrap, incl.
     * the must-enroll-mfa gate) stays open so a staff member can always reach a
     * protected state without already holding a second factor.
     */
    private fun requireStepUpForAdditionalEnrollment(userId: UUID, request: HttpServletRequest) {
        if (staffMfaService.isEnrolled(userId)) {
            reAuthService.requireStepUpFromRequest(request, userId)
        }
    }

    @GetMapping("/credentials")
    fun list(@AuthenticationPrincipal user: User?): ResponseEntity<ApiResponse<List<StaffCredentialDto>>> {
        val u = requireStaff(user)
        val creds = staffMfaService.listCredentials(u.requireId())
            .map { StaffCredentialDto(requireNotNull(it.id), it.label, it.createdAt, it.lastUsedAt) }
        return ResponseEntity.ok(ApiResponse.success(creds))
    }

    @DeleteMapping("/credentials/{id}")
    fun remove(
        @AuthenticationPrincipal user: User?,
        @PathVariable id: UUID,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        val u = requireStaff(user)
        // Factor changes are privileged events — require fresh step-up so a hijacked session can't
        // silently strip a passkey (which would downgrade the account back to OTP-base).
        reAuthService.requireStepUpFromRequest(request, u.requireId())
        staffMfaService.removeCredential(u.requireId(), id)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Passkey удалён"))
    }

    @PostMapping("/recovery-codes")
    fun recoveryCodes(
        @AuthenticationPrincipal user: User?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<List<String>>> {
        val u = requireStaff(user)
        reAuthService.requireStepUpFromRequest(request, u.requireId())
        return ResponseEntity.ok(ApiResponse.success(staffMfaService.generateRecoveryCodes(u.requireId())))
    }

    private fun requireStaff(user: User?): User {
        if (user == null || !user.role.isStaff) throw BusinessRuleException("Доступно только сотрудникам")
        return user
    }

    private fun User.requireId(): UUID = requireNotNull(id) { "Authenticated user has no id (JPA invariant)" }
}
