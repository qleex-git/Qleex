package com.qleex.security

import com.qleex.auth.AccessTokenBlocklistService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.slf4j.MDC
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import java.util.*

class JwtAuthFilterTest {

    private val jwtService: JwtService = mock()
    private val userRepository: UserRepository = mock()
    private val masterActivityService: com.qleex.masters.MasterActivityService = mock()
    private val accessTokenBlocklistService: AccessTokenBlocklistService = mock()
    private lateinit var filter: JwtAuthFilter

    @BeforeEach
    fun setUp() {
        filter = JwtAuthFilter(
            jwtService, userRepository, masterActivityService, accessTokenBlocklistService,
            com.qleex.auth.RequestSurfaceResolver(),
        )
        SecurityContextHolder.clearContext()
        MDC.clear()
    }

    @Test
    fun `no Authorization header passes through without authentication`() {
        val req = MockHttpServletRequest()
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(req, res, chain)

        assertNull(SecurityContextHolder.getContext().authentication)
        verifyNoInteractions(jwtService)
    }

    @Test
    fun `non-Bearer header passes through without authentication`() {
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Basic abc123")
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        filter.doFilter(req, res, chain)

        assertNull(SecurityContextHolder.getContext().authentication)
        verifyNoInteractions(jwtService)
    }

    @Test
    fun `invalid token passes through without authentication`() {
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer invalid-token")
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("invalid-token")).thenReturn(false)

        filter.doFilter(req, res, chain)

        assertNull(SecurityContextHolder.getContext().authentication)
        verify(jwtService).isTokenValid("invalid-token")
        verify(jwtService, never()).extractUserId(any())
    }

    @Test
    fun `valid token but user not found passes through without authentication`() {
        val userId = UUID.randomUUID()
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer valid-token")
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("valid-token")).thenReturn(true)
        whenever(jwtService.extractUserId("valid-token")).thenReturn(userId)
        whenever(userRepository.findById(userId)).thenReturn(Optional.empty())

        filter.doFilter(req, res, chain)

        assertNull(SecurityContextHolder.getContext().authentication)
    }

    @Test
    fun `valid token sets SecurityContext authentication and MDC userId`() {
        val userId = UUID.randomUUID()
        val user = testUser(id = userId, role = Role.CLIENT)
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer valid-token")
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("valid-token")).thenReturn(true)
        whenever(jwtService.extractUserId("valid-token")).thenReturn(userId)
        whenever(jwtService.extractRole("valid-token")).thenReturn("CLIENT")
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        filter.doFilter(req, res, chain)

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        assertEquals(user, auth!!.principal)
        assertTrue(auth.authorities.any { it.authority == "ROLE_CLIENT" })
    }

    @Test
    fun `token surface mismatch with request origin passes through without authentication`() {
        val userId = UUID.randomUUID()
        val user = testUser(id = userId, role = Role.MASTER)
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer valid-token")
        req.addHeader("Origin", "https://admin.qleex.com") // request surface = ADMIN
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("valid-token")).thenReturn(true)
        whenever(jwtService.extractUserId("valid-token")).thenReturn(userId)
        whenever(jwtService.extractSurface("valid-token")).thenReturn(com.qleex.auth.AuthSurface.MASTER)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        filter.doFilter(req, res, chain)

        // MASTER token replayed from the admin surface → rejected (no auth set).
        assertNull(SecurityContextHolder.getContext().authentication)
    }

    @Test
    fun `token surface matching request origin authenticates`() {
        val userId = UUID.randomUUID()
        val user = testUser(id = userId, role = Role.MASTER)
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer valid-token")
        req.addHeader("Origin", "https://master.qleex.com") // request surface = MASTER
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("valid-token")).thenReturn(true)
        whenever(jwtService.extractUserId("valid-token")).thenReturn(userId)
        whenever(jwtService.extractSurface("valid-token")).thenReturn(com.qleex.auth.AuthSurface.MASTER)
        whenever(jwtService.extractRole("valid-token")).thenReturn("MASTER")
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))

        filter.doFilter(req, res, chain)

        assertNotNull(SecurityContextHolder.getContext().authentication)
    }

    @Test
    fun `extractUserId exception passes through without authentication`() {
        val req = MockHttpServletRequest()
        req.addHeader("Authorization", "Bearer broken-token")
        val res = MockHttpServletResponse()
        val chain = MockFilterChain()

        whenever(jwtService.isTokenValid("broken-token")).thenReturn(true)
        whenever(jwtService.extractUserId("broken-token")).thenThrow(RuntimeException("parse error"))

        filter.doFilter(req, res, chain)

        assertNull(SecurityContextHolder.getContext().authentication)
    }
}
