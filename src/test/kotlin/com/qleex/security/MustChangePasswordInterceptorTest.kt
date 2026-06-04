package com.qleex.security

import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import java.io.PrintWriter
import java.io.StringWriter

class MustChangePasswordInterceptorTest {

    private val interceptor = MustChangePasswordInterceptor()
    private val request: HttpServletRequest = mock()

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    private fun authenticate(principal: Any) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(principal, null, emptyList())
    }

    @Test
    fun `staff holding a temp password is blocked with 409 PASSWORD_CHANGE_REQUIRED`() {
        authenticate(testUser(role = Role.ADMIN).apply { mustChangePassword = true })
        val sw = StringWriter()
        val response: HttpServletResponse = mock { on { writer } doReturn PrintWriter(sw) }

        val proceed = interceptor.preHandle(request, response, Any())

        assertFalse(proceed)
        verify(response).status = 409
        assertTrue(sw.toString().contains("PASSWORD_CHANGE_REQUIRED"))
    }

    @Test
    fun `staff without the flag proceeds`() {
        authenticate(testUser(role = Role.ADMIN).apply { mustChangePassword = false })
        val response: HttpServletResponse = mock()

        assertTrue(interceptor.preHandle(request, response, Any()))
    }

    @Test
    fun `non-staff principal proceeds`() {
        authenticate(testUser(role = Role.CLIENT).apply { mustChangePassword = true })
        val response: HttpServletResponse = mock()

        assertTrue(interceptor.preHandle(request, response, Any()))
    }

    @Test
    fun `non-User principal proceeds`() {
        authenticate("anonymousUser")
        val response: HttpServletResponse = mock()

        assertTrue(interceptor.preHandle(request, response, Any()))
    }
}
