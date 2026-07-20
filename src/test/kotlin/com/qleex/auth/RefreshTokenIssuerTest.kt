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
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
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
    fun `a re-login on a known device continues its session instead of opening a second one`() {
        // Every login used to mint a fresh sid and leave the old row live — one
        // browser showed 5-6 indistinguishable "active sessions" per day, and
        // "revoke this device" had to guess which was real.
        val user = testUser()
        val existingSid = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        val previous = RefreshToken(
            user = user,
            tokenHash = "old-hash",
            deviceId = "device-1",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            sessionId = existingSid,
            createdAt = Instant.now(clock),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByUserIdAndDeviceIdNewestFirst(any(), any()))
            .thenReturn(listOf(previous))
        whenever(refreshTokenRepository.deleteRowById(any())).thenReturn(1)
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = "device-1")

        assertEquals(existingSid, saved.sessionId)
        // The continued session keeps its ORIGINAL start time: /me/sessions must not
        // claim the session began on this reload, and NewDeviceLoginNotifier keys
        // "is this device already known" off exactly this timestamp.
        assertEquals(previous.createdAt, saved.createdAt)
        // The superseded row must be gone BEFORE the insert — session_id is UNIQUE (V68).
        // Conditional delete, not remove()+flush(): a concurrent login on the same
        // device must be DETECTED via the row count, not raise StaleStateException
        // (which poisons the transaction) or collide on the inherited session_id.
        val inOrder = inOrder(refreshTokenRepository)
        inOrder.verify(refreshTokenRepository).deleteRowById(previous.id!!)
        inOrder.verify(refreshTokenRepository).save(any<RefreshToken>())
    }

    @Test
    fun `a concurrent login on the same device does not steal the winner's session`() {
        // Double-submitted OTP / retried request / two tabs finishing a magic link:
        // both reads see the same row, only one delete matches. The loser must mint a
        // fresh sid rather than insert a second row on the winner's session_id
        // (UNIQUE) or crash the login with a stale-state 500.
        val user = testUser()
        val contestedSid = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd")
        val previous = RefreshToken(
            user = user,
            tokenHash = "old-hash",
            deviceId = "device-1",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            sessionId = contestedSid,
            createdAt = Instant.now(clock),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByUserIdAndDeviceIdNewestFirst(any(), any()))
            .thenReturn(listOf(previous))
        whenever(refreshTokenRepository.deleteRowById(any())).thenReturn(0) // the other login won
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = "device-1")

        assertNotEquals(contestedSid, saved.sessionId)
        assertEquals(Instant.now(clock), saved.createdAt) // a fresh session, freshly started
    }

    @Test
    fun `a blank deviceId is not an identity — it never adopts another device's session`() {
        // Nothing upstream guarantees uniqueness or even non-emptiness. Treating ""
        // as a device would let a laptop login delete the row a phone created and
        // sign the phone out at its next refresh.
        val user = testUser()
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        issuer.saveRefreshToken(user, "raw", deviceId = "  ")

        verify(refreshTokenRepository, never()).findByUserIdAndDeviceIdNewestFirst(any(), any())
        verify(refreshTokenRepository, never()).deleteRowById(any())
    }

    @Test
    fun `a session on ANOTHER surface is never adopted (surfaces stay isolated)`() {
        val user = testUser()
        val otherSurface = RefreshToken(
            user = user,
            tokenHash = "old-hash",
            deviceId = "device-1",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            surface = "MASTER",
            sessionId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc"),
            createdAt = Instant.now(clock),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByUserIdAndDeviceIdNewestFirst(any(), any()))
            .thenReturn(listOf(otherSurface))
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        // No resolver wired → this login resolves to a null surface, which must not
        // match the MASTER row.
        val saved = issuer.saveRefreshToken(user, "raw", deviceId = "device-1")

        assertNotEquals(otherSurface.sessionId, saved.sessionId)
        verify(refreshTokenRepository, never()).deleteRowById(any())
    }

    @Test
    fun `without a deviceId there is nothing to match on — a fresh session is minted`() {
        val user = testUser()
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val saved = issuer.saveRefreshToken(user, "raw", deviceId = null)

        assertNotNull(saved.sessionId)
        verify(refreshTokenRepository, never()).findByUserIdAndDeviceIdNewestFirst(any(), any())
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
