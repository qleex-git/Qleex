package com.qleex.security

import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

/**
 * Blocks privileged staff endpoints while the authenticated staff member still holds a
 * TEMPORARY password (`User.mustChangePassword == true`) — they must change it first.
 *
 * Registered (see [WebMvcConfig]) over `/api/v1/admin/**` + `/api/v1/support/**` only.
 * Deliberately NOT over `/api/v1/auth/**` (so the self-service change-password endpoint stays
 * reachable) nor `/api/v1/app/**` (generic authenticated surface, incl. whoami — the
 * frontend needs it to detect the flag and route to the change-password page).
 *
 * Returns 409 with error code `PASSWORD_CHANGE_REQUIRED`; the frontend maps that to a redirect.
 */
@Component
class MustChangePasswordInterceptor : HandlerInterceptor {

    override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
        val principal = SecurityContextHolder.getContext().authentication?.principal
        if (principal is User && principal.role.isStaff && principal.mustChangePassword) {
            response.status = HttpStatus.CONFLICT.value()
            response.contentType = MediaType.APPLICATION_JSON_VALUE
            response.characterEncoding = "UTF-8"
            response.writer.write(
                """{"success":false,"message":"Требуется смена временного пароля","error":"PASSWORD_CHANGE_REQUIRED"}""",
            )
            return false
        }
        return true
    }
}
