package com.qleex.auth

import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Phase D — dedicated coverage for the C1.1 extraction.
 *
 * RefreshTokenIssuer is the security-critical token-mint primitive
 * layer (generateRawToken, hashToken, saveRefreshToken,
 * populateSessionMetadata). Tests pin the entropy + hash + sessionId
 * contracts that the rest of the auth stack depends on.
 */
@ExtendWith(MockitoExtension::class)
class RefreshTokenIssuerTest {

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository

    private lateinit var clock: Clock
    private lateinit var issuer: RefreshTokenIssuer

    @BeforeEach
    fun setUp() {
        clock = Clock.fixed(Instant.parse("2026-05-27T10:00:00Z"), ZoneId.of("UTC"))
        issuer = RefreshTokenIssuer(
            refreshTokenRepository = refreshTokenRepository,
            clock = clock,
            refreshTokenExpiration = 2_592_000_000L, // 30 days
        )
    }

    @Test
    fun `generateRawToken returns 256-bit URL-safe base64 without padding`() {
        val token = issuer.generateRawToken()
        // 256 bits ÷ 6 bits/char = 43 base64 chars (no padding).
        assertEquals(43, token.length)
        // URL-safe alphabet only — no `+` `/` `=`.
        assertTrue(token.matches(Regex("^[A-Za-z0-9_-]+$")),
            "expected URL-safe base64, got: $token")
    }

    @Test
    fun `generateRawToken returns different tokens on every call (entropy check)`() {
        val tokens = (1..100).map { issuer.generateRawToken() }.toSet()
        // Birthday-paradox: 100 draws from 2^256 space, collision probability
        // ≈ 10⁻⁷² — well below cosmic-ray bit-flip rate. A failure here means
        // SecureRandom is broken or a JCE provider replaced it with a
        // deterministic stub.
        assertEquals(100, tokens.size,
            "SecureRandom produced a collision in 100 draws — check provider or threading")
    }

    @Test
    fun `hashToken is deterministic SHA-256 base64`() {
        val raw = "deterministic-input"
        val h1 = issuer.hashToken(raw)
        val h2 = issuer.hashToken(raw)
        assertEquals(h1, h2, "hashToken must be deterministic for the same input")
        // SHA-256 in base64 = 44 chars including the `=` padding.
        assertEquals(44, h1.length)
    }

    @Test
    fun `hashToken produces different output for different inputs`() {
        val h1 = issuer.hashToken("input-a")
        val h2 = issuer.hashToken("input-b")
        assertNotEquals(h1, h2)
    }

    @Test
    fun `saveRefreshToken hashes the raw token before persisting (raw never stored)`() {
        val user = testUser()
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw-token-value", deviceId = "device-1")

        val savedCaptor = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(savedCaptor.capture())
        val persisted = savedCaptor.firstValue
        assertEquals(issuer.hashToken("raw-token-value"), persisted.tokenHash)
        assertNotEquals("raw-token-value", persisted.tokenHash, "raw token must never be persisted")
        assertEquals("device-1", persisted.deviceId)
        assertEquals(saved, persisted)
    }

    @Test
    fun `saveRefreshToken mints fresh sessionId when inheritSessionId is null (initial login)`() {
        val user = testUser()
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = null, inheritSessionId = null)
        assertNotNull(saved.sessionId)
    }

    @Test
    fun `saveRefreshToken inherits sessionId when provided (rotation path)`() {
        val user = testUser()
        val originalSid = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = "d", inheritSessionId = originalSid)
        assertEquals(originalSid, saved.sessionId,
            "rotation must carry sessionId forward — V68 logical-session invariant")
    }

    @Test
    fun `saveRefreshToken sets expiresAt from clock + configured expiration`() {
        val user = testUser()
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = null)
        val expectedExpiresAt = Instant.now(clock).plusMillis(2_592_000_000L)
        assertEquals(expectedExpiresAt, saved.expiresAt)
    }
}
