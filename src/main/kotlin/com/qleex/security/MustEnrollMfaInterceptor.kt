package com.qleex.security

import com.qleex.auth.StaffAuthProperties
import com.qleex.auth.mfa.StaffMfaService
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

/**
 * Blocks privileged staff endpoints (admin + support) while MFA enrollment is REQUIRED but the
 * staff member has zero passkeys. Authoritative condition = `app.auth.staff.mfa-required` flag AND
 * zero credentials (the `must_reenroll_mfa` column is only a soft FE prompt). Default off →
 * email-OTP stays the base method until enrollment is enforced org-wide.
 *
 * Registered AFTER MustChangePasswordInterceptor (order: change-password → enroll-MFA), over
 * admin/support only. Deps are injected via ObjectProvider so the bean still constructs in
 * @WebMvcTest slices (where StaffMfaService/StaffAuthProperties aren't loaded) — there the
 * providers resolve to nothing and the interceptor allows through (mfa-required is off anyway).
 * Returns 409 `MFA_ENROLLMENT_REQUIRED`; the frontend maps it to the /auth/mfa-setup page.
 */
@Component
class MustEnrollMfaInterceptor(
    private val staffAuthProperties: ObjectProvider<StaffAuthProperties>,
    private val staffMfaService: ObjectProvider<StaffMfaService>,
) : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val props = staffAuthProperties.getIfAvailable() ?: return true
        if (!props.mfaRequired) return true
        val mfa = staffMfaService.getIfAvailable() ?: return true
        val principal = SecurityContextHolder.getContext().authentication?.principal
        val userId = (principal as? User)?.takeIf { it.role.isStaff }?.id ?: return true
        if (mfa.isEnrolled(userId)) return true
        response.status = HttpStatus.CONFLICT.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = "UTF-8"
        response.writer.write(
            """{"success":false,"message":"Требуется регистрация passkey","error":"MFA_ENROLLMENT_REQUIRED"}""",
        )
        return false
    }
}
