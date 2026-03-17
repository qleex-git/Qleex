package com.qleex.security

import com.qleex.auth.AccountContext
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Base64

class JwtServiceTest {

    private lateinit var jwtService: JwtService

    private val secret = Base64.getEncoder().encodeToString("super-secret-key-for-tests-32chars!!".toByteArray())
    private val accessTokenExpiration = 900_000L // 15 min

    @BeforeEach
    fun setUp() {
        jwtService = JwtService(secret, accessTokenExpiration, 300_000L)
    }

    @Test
    fun `generateAccessToken returns valid JWT`() {
        val user = testUser(role = Role.CLIENT)
        val token = jwtService.generateAccessToken(user)

        assertNotNull(token)
        assertTrue(token.split(".").size == 3)
    }

    @Test
    fun `extractUserId returns correct user id`() {
        val user = testUser()
        val token = jwtService.generateAccessToken(user)

        assertEquals(user.id, jwtService.extractUserId(token))
    }

    @Test
    fun `extractRole returns correct role`() {
        val user = testUser(role = Role.MASTER)
        val token = jwtService.generateAccessToken(user)

        assertEquals("MASTER", jwtService.extractRole(token))
    }

    @Test
    fun `isTokenValid returns true for valid token`() {
        val user = testUser()
        val token = jwtService.generateAccessToken(user)

        assertTrue(jwtService.isTokenValid(token))
    }

    @Test
    fun `isTokenValid returns false for expired token`() {
        val shortLivedService = JwtService(secret, -1000L, -1000L) // already expired
        val user = testUser()
        val token = shortLivedService.generateAccessToken(user)

        assertFalse(jwtService.isTokenValid(token))
    }

    @Test
    fun `isTokenValid returns false for tampered token`() {
        val user = testUser()
        val token = jwtService.generateAccessToken(user) + "tampered"

        assertFalse(jwtService.isTokenValid(token))
    }

    @Test
    fun `isTokenValid returns false for garbage string`() {
        assertFalse(jwtService.isTokenValid("not.a.jwt"))
    }

    @Test
    fun `different roles are encoded correctly`() {
        for (role in Role.entries) {
            val user = testUser(role = role)
            val token = jwtService.generateAccessToken(user)
            assertEquals(role.name, jwtService.extractRole(token))
        }
    }

    // --- I25-A0: ctx claim ---

    @Test
    fun `generateAccessToken includes ctx claim`() {
        val user = testUser(role = Role.MASTER, accountContext = AccountContext.MASTER)
        val token = jwtService.generateAccessToken(user)

        assertEquals(AccountContext.MASTER, jwtService.extractContext(token))
    }

    @Test
    fun `extractContext returns AccountContext enum`() {
        val clientUser = testUser(role = Role.CLIENT, accountContext = AccountContext.CLIENT)
        val token = jwtService.generateAccessToken(clientUser)

        val ctx = jwtService.extractContext(token)
        assertEquals(AccountContext.CLIENT, ctx)
    }
}
