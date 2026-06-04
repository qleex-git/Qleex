package com.qleex.auth

import com.qleex.admin.StaffManagementService
import com.qleex.auth.dto.StaffConfirmEmailDto
import com.qleex.common.response.ApiResponse
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Staff email-confirm via the emailed invite link (permitAll — the single-use token is the auth).
 * Consuming the token flips the staff EMAIL identity to verified, unblocking staff login.
 * Standalone controller (not folded into AuthController) so it doesn't widen AuthController's
 * @WebMvcTest slices.
 */
@RestController
@RequestMapping("/api/v1/auth/staff")
class StaffConfirmEmailController(
    private val staffManagementService: StaffManagementService,
) {

    @PostMapping("/confirm-email")
    fun confirmEmail(
        @Valid @RequestBody dto: StaffConfirmEmailDto,
    ): ResponseEntity<ApiResponse<Unit>> {
        staffManagementService.confirmEmail(dto.token)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Почта подтверждена"))
    }
}
