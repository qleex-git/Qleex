package com.qleex.security

import com.qleex.auth.AccountContext
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.core.env.Environment
import org.springframework.mock.env.MockEnvironment
import java.util.Base64

class JwtServiceTest {

    private lateinit var jwtService: JwtService

    private val secret = Base64.getEncoder().encodeToString("super-secret-key-for-tests-32chars!!".toByteArray())
    private val accessTokenExpiration = 900_000L // 15 min

    private fun testEnvironment(vararg profiles: String): Environment =
        MockEnvironment().apply { setActiveProfiles(*profiles) }

    @BeforeEach
    fun setUp() {
        jwtService = JwtService(secret, "", accessTokenExpiration, 300_000L, testEnvironment("test"))
        jwtService.validateSecret()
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
        val shortLivedService = JwtService(secret, "", -1000L, -1000L, testEnvironment("test"))
        shortLivedService.validateSecret()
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

    // --- Startup validation ---

    @Test
    fun `short secret allowed in test profile`() {
        // 20-char Base64 = 15 bytes — below HMAC-SHA256 minimum but allowed in test
        val shortSecret = Base64.getEncoder().encodeToString("fifteen-byte-k!".toByteArray())
        val svc = JwtService(shortSecret, "", accessTokenExpiration, 300_000L, testEnvironment("test"))
        svc.validateSecret() // Should not throw — insecure profile
    }

    @Test
    fun `short secret allowed in local profile`() {
        val shortSecret = Base64.getEncoder().encodeToString("fifteen-byte-k!".toByteArray())
        val svc = JwtService(shortSecret, "", accessTokenExpiration, 300_000L, testEnvironment("local"))
        svc.validateSecret() // Should not throw — insecure profile
    }

    @Test
    fun `short secret rejected in prod profile`() {
        val shortSecret = Base64.getEncoder().encodeToString("fifteen-byte-k!".toByteArray())
        val svc = JwtService(shortSecret, "", accessTokenExpiration, 300_000L, testEnvironment("prod"))

        assertThrows(IllegalArgumentException::class.java) { svc.validateSecret() }
    }

    @Test
    fun `valid long secret accepted in prod profile`() {
        // 48-char Base64 = 36 bytes — exceeds HMAC-SHA256 32-byte minimum
        val longSecret = Base64.getEncoder()
            .encodeToString("this-is-a-long-enough-secret-for-prod-usage!!!".toByteArray())
        val svc = JwtService(longSecret, "", accessTokenExpiration, 300_000L, testEnvironment("prod"))
        svc.validateSecret() // Should not throw
    }

    @Test
    fun `invalid Base64 secret rejected regardless of profile`() {
        val svc = JwtService("not-valid-base64!!!", "", accessTokenExpiration, 300_000L, testEnvironment("test"))

        assertThrows(IllegalStateException::class.java) { svc.validateSecret() }
    }

    // ── Dual-key rotation (W3.1) ──────────────────────────────────────

    @Test
    fun `token signed by primary verifies with dual-key configuration`() {
        val secondary = Base64.getEncoder().encodeToString("secondary-key-for-rotation-tests!!".toByteArray())
        val svc = JwtService(secret, secondary, accessTokenExpiration, 300_000L, testEnvironment("test"))
        svc.validateSecret()
        val user = testUser()
        val token = svc.generateAccessToken(user)

        // Same service verifies own token (primary path).
        assertEquals(user.id, svc.extractUserId(token))
    }

    @Test
    fun `token signed by old key still verifies after rotation (secondary fallback)`() {
        val oldKey = Base64.getEncoder().encodeToString("old-secret-now-rotated-to-secondary!!".toByteArray())
        val newKey = Base64.getEncoder().encodeToString("brand-new-primary-secret-after-rotate!".toByteArray())

        // Phase 1: only oldKey exists. Issue token.
        val oldSvc = JwtService(oldKey, "", accessTokenExpiration, 300_000L, testEnvironment("test"))
        oldSvc.validateSecret()
        val token = oldSvc.generateAccessToken(testUser())

        // Phase 2: rotated. primary=newKey, secondary=oldKey. Old token must still verify.
        val rotatedSvc = JwtService(newKey, oldKey, accessTokenExpiration, 300_000L, testEnvironment("test"))
        rotatedSvc.validateSecret()
        assertNotNull(rotatedSvc.extractUserId(token), "Old-key token must verify via secondary")
    }

    @Test
    fun `token signed by completely unknown key fails (no fallback)`() {
        val unrelated = Base64.getEncoder().encodeToString("totally-unrelated-attacker-key!!!!".toByteArray())
        val attackerSvc = JwtService(unrelated, "", accessTokenExpiration, 300_000L, testEnvironment("test"))
        attackerSvc.validateSecret()
        val attackerToken = attackerSvc.generateAccessToken(testUser())

        // Defender uses primary + secondary — neither matches attacker key.
        val secondary = Base64.getEncoder().encodeToString("secondary-key-for-rotation-tests!!".toByteArray())
        val defenderSvc = JwtService(secret, secondary, accessTokenExpiration, 300_000L, testEnvironment("test"))
        defenderSvc.validateSecret()

        assertThrows(io.jsonwebtoken.security.SignatureException::class.java) {
            defenderSvc.extractUserId(attackerToken)
        }
    }

    @Test
    fun `new tokens are always signed by primary, never by secondary`() {
        val secondary = Base64.getEncoder().encodeToString("secondary-key-for-rotation-tests!!".toByteArray())
        val svc = JwtService(secret, secondary, accessTokenExpiration, 300_000L, testEnvironment("test"))
        svc.validateSecret()
        val token = svc.generateAccessToken(testUser())

        // Service that only knows primary must verify the new token (proves it was primary-signed).
        val primaryOnly = JwtService(secret, "", accessTokenExpiration, 300_000L, testEnvironment("test"))
        primaryOnly.validateSecret()
        assertTrue(primaryOnly.isTokenValid(token))
    }

    @Test
    fun `identical primary and secondary rejected in prod`() {
        val sameKey = Base64.getEncoder()
            .encodeToString("this-is-a-long-enough-secret-for-prod-usage!!!".toByteArray())
        val svc = JwtService(sameKey, sameKey, accessTokenExpiration, 300_000L, testEnvironment("prod"))

        assertThrows(IllegalArgumentException::class.java) { svc.validateSecret() }
    }

    @Test
    fun `invalid Base64 secondary rejected when set`() {
        val svc = JwtService(secret, "not-valid-base64!!!", accessTokenExpiration, 300_000L, testEnvironment("test"))

        assertThrows(IllegalStateException::class.java) { svc.validateSecret() }
    }

    @Test
    fun `expired token does not fall through to secondary`() {
        val secondary = Base64.getEncoder().encodeToString("secondary-key-for-rotation-tests!!".toByteArray())
        // Issue an expired token via short-lived primary svc.
        val expiredSvc = JwtService(secret, "", -1000L, -1000L, testEnvironment("test"))
        expiredSvc.validateSecret()
        val expiredToken = expiredSvc.generateAccessToken(testUser())

        val verifySvc = JwtService(secret, secondary, accessTokenExpiration, 300_000L, testEnvironment("test"))
        verifySvc.validateSecret()

        // Должен быть ExpiredJwtException — НЕ SignatureException, secondary fallback не должен срабатывать.
        assertThrows(io.jsonwebtoken.ExpiredJwtException::class.java) {
            verifySvc.extractUserId(expiredToken)
        }
    }

    @Test
    fun `expired token signed by old key throws ExpiredJwtException via secondary path`() {
        // Phase 1 → Phase 2 scenario: token issued under oldKey, then rotated → secondary=oldKey.
        // Token is also expired. Secondary's parse must throw ExpiredJwtException (not SignatureException),
        // signalling that rotation key validates the signature but TTL still applies.
        val oldKey = Base64.getEncoder().encodeToString("rotation-old-key-for-expired-test!".toByteArray())
        val newKey = Base64.getEncoder().encodeToString("rotation-new-primary-after-rotate!".toByteArray())

        val oldSvcShortLived = JwtService(oldKey, "", -1000L, -1000L, testEnvironment("test"))
        oldSvcShortLived.validateSecret()
        val expiredOldToken = oldSvcShortLived.generateAccessToken(testUser())

        val rotatedSvc = JwtService(newKey, oldKey, accessTokenExpiration, 300_000L, testEnvironment("test"))
        rotatedSvc.validateSecret()

        // Primary (newKey) → SignatureException → fallback to secondary (oldKey) → token expired
        // → ExpiredJwtException. Не SignatureException, не silent success.
        assertThrows(io.jsonwebtoken.ExpiredJwtException::class.java) {
            rotatedSvc.extractUserId(expiredOldToken)
        }
    }

    @Test
    fun `identical primary and secondary rejected in test profile too (not just prod)`() {
        val sameKey = Base64.getEncoder().encodeToString("identical-key-test!!!!!!!!!!!!!!!".toByteArray())
        val svc = JwtService(sameKey, sameKey, accessTokenExpiration, 300_000L, testEnvironment("test"))

        // W3 audit-fix: identity check теперь unconditional, не только prod.
        assertThrows(IllegalArgumentException::class.java) { svc.validateSecret() }
    }
}
