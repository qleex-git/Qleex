package com.qleex.security

import com.qleex.auth.AccessTokenBlocklistService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import java.util.*

class JwtAuthFilterPermissionTest {

    private val jwtService: JwtService = mock()
    private val userRepository: UserRepository = mock()
    private val masterActivityService: com.qleex.masters.MasterActivityService = mock()
    private val accessTokenBlocklistService: AccessTokenBlocklistService = mock()
    private val filter = JwtAuthFilter(
        jwtService, userRepository, masterActivityService, accessTokenBlocklistService,
        com.qleex.auth.RequestSurfaceResolver(),
    )

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val token = "valid.jwt.token"

    @BeforeEach
    fun setup() {
        SecurityContextHolder.clearContext()
    }

    private fun doFilter(bearerToken: String = "Bearer $token"): MockHttpServletResponse {
        val request = MockHttpServletRequest().apply { addHeader("Authorization", bearerToken) }
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)
        return response
    }

    private fun setupValidToken(role: Role) {
        whenever(jwtService.isTokenValid(token)).thenReturn(true)
        whenever(jwtService.extractUserId(token)).thenReturn(userId)
        whenever(jwtService.extractRole(token)).thenReturn(role.name)
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(testUser(id = userId, role = role)))
    }

    @Test
    fun `ADMIN gets STAFF authority and permissions`() {
        setupValidToken(Role.ADMIN)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertTrue("ROLE_ADMIN" in authorityNames)
        assertTrue("STAFF" in authorityNames)
        assertTrue("PERM_VIEW_USERS" in authorityNames)
        assertTrue("PERM_VIEW_ANALYTICS" in authorityNames)
    }

    @Test
    fun `SUPER_ADMIN gets all permissions including VIEW_ACTUATOR`() {
        setupValidToken(Role.SUPER_ADMIN)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertTrue("STAFF" in authorityNames)
        assertTrue("PERM_VIEW_ACTUATOR" in authorityNames)
        assertTrue("PERM_CHANGE_USER_ROLE" in authorityNames)
        assertTrue("PERM_FORCE_CAPTURE" in authorityNames)
    }

    @Test
    fun `CLIENT gets no STAFF authority and no permissions`() {
        setupValidToken(Role.CLIENT)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertEquals(listOf("ROLE_CLIENT"), authorityNames)
        assertFalse("STAFF" in authorityNames)
    }

    @Test
    fun `MASTER gets no STAFF authority`() {
        setupValidToken(Role.MASTER)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertEquals(listOf("ROLE_MASTER"), authorityNames)
    }

    @Test
    fun `FINANCE gets STAFF authority and payment permissions`() {
        setupValidToken(Role.FINANCE)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertTrue("STAFF" in authorityNames)
        assertTrue("PERM_FORCE_CAPTURE" in authorityNames)
        assertTrue("PERM_FORCE_CANCEL" in authorityNames)
        assertFalse("PERM_VIEW_ANALYTICS" in authorityNames)
    }

    @Test
    fun `SUPPORT gets STAFF authority and ticket permissions`() {
        setupValidToken(Role.SUPPORT)
        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNotNull(auth)
        val authorityNames = auth!!.authorities.map { it.authority }
        assertTrue("STAFF" in authorityNames)
        assertTrue("PERM_VIEW_TICKETS" in authorityNames)
        assertTrue("PERM_REPLY_TICKET" in authorityNames)
        assertFalse("PERM_FORCE_CAPTURE" in authorityNames)
    }

    @Test
    fun `suspended user results in anonymous - no authentication set`() {
        // DB role is now used (not JWT claim). Suspended users are blocked → no auth set.
        whenever(jwtService.isTokenValid(token)).thenReturn(true)
        whenever(jwtService.extractUserId(token)).thenReturn(userId)
        whenever(userRepository.findById(userId)).thenReturn(
            Optional.of(testUser(id = userId, role = Role.CLIENT, status = com.qleex.users.enums.UserStatus.SUSPENDED))
        )

        doFilter()

        val auth = SecurityContextHolder.getContext().authentication
        assertNull(auth)
    }

    @Test
    fun `no Authorization header results in anonymous`() {
        val request = MockHttpServletRequest()
        val response = MockHttpServletResponse()
        val chain = MockFilterChain()
        filter.doFilter(request, response, chain)

        val auth = SecurityContextHolder.getContext().authentication
        assertNull(auth)
    }
}
