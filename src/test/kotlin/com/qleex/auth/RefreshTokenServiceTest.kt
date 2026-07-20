package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.security.JwtService
import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InOrder
import org.mockito.Mock
import org.mockito.Mockito.inOrder
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.security.authentication.BadCredentialsException
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Phase D — dedicated coverage for the C1.2 extraction.
 *
 * AuthServiceTest exercises the high-level happy-path / device-mismatch
 * / reuse-detection / expired paths via delegation. This class covers
 * the edge cases AuthServiceTest doesn't:
 *  - device binding as a detection signal: audit row + counter, never a rejection.
 *  - sessionId carry-forward across rotation (V68 contract).
 *  - access-token blocklist invocation on reuse detection.
 *  - issuer.hashToken being called with the raw refresh token.
 */
@ExtendWith(MockitoExtension::class)
class RefreshTokenServiceTest {

    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository
    @Mock lateinit var refreshTokenReuseService: RefreshTokenReuseService
    @Mock lateinit var accessTokenBlocklistService: AccessTokenBlocklistService
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var jwtService: JwtService

    private lateinit var clock: Clock
    private lateinit var objectMapper: ObjectMapper
    private lateinit var issuer: RefreshTokenIssuer
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var service: RefreshTokenService

    @BeforeEach
    fun setUp() {
        clock = Clock.fixed(Instant.parse("2026-05-27T10:00:00Z"), ZoneId.of("UTC"))
        objectMapper = ObjectMapper()
        meterRegistry = SimpleMeterRegistry()
        issuer = RefreshTokenIssuer(
            refreshTokenRepository = refreshTokenRepository,
            clock = clock,
            refreshTokenExpiration = 2_592_000_000L,
        )
        // Rotation asks the DB how many rows its conditional delete matched; the
        // default 0 would read as "a concurrent rotation won" in every test.
        org.mockito.Mockito.lenient()
            .`when`(refreshTokenRepository.deleteRowById(any()))
            .thenReturn(1)
        service = RefreshTokenService(
            refreshTokenRepository = refreshTokenRepository,
            refreshTokenReuseService = refreshTokenReuseService,
            accessTokenBlocklistService = accessTokenBlocklistService,
            auditService = auditService,
            jwtService = jwtService,
            objectMapper = objectMapper,
            issuer = issuer,
            meterRegistry = meterRegistry,
            clock = clock,
        )
    }

    @Test
    fun `logout deletes the session row so the RT stops being refreshable`() {
        // Logout was cookie-only: the row survived its full 30 days, so a captured
        // RT kept minting access tokens after the user signed out.
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)

        assertTrue(service.logout("raw"))

        verify(refreshTokenRepository).delete(storedToken)
        verify(auditService).log(
            action = eq("LOGOUT"),
            actorId = eq(user.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        // NOT marked as used: a stale tab replaying this token after logout is
        // benign, and marking it would trip reuse-detection on the OTHER sessions.
        verify(refreshTokenReuseService, never()).markAsUsed(any(), any())
    }

    @Test
    fun `logout on an unknown token is silent and idempotent (never an existence oracle)`() {
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)

        assertFalse(service.logout("garbage"))

        verify(refreshTokenRepository, never()).delete(any<RefreshToken>())
        verify(accessTokenBlocklistService, never()).revokeAllBefore(any())
        verify(refreshTokenRepository, never()).deleteAllByUserId(any())
    }

    @Test
    fun `device-bound token whose request omits deviceId still refreshes, and stays silent`() {
        // Device binding is a DETECTION signal, not a gate (OWASP Session Management).
        // The old behaviour deleted the RT and returned a terminal 401 — an
        // unrecoverable logout for every Safari/iOS user whose script-writable
        // storage was wiped by ITP while the server-set 30-day qleex_rt survived.
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = null))

        // Silent BY DESIGN. An absent id keeps the existing binding, so the condition
        // would be true again on the next refresh, and the next — one audit row every
        // ~15 minutes for 30 days (~2900 per affected user) into an append-only
        // hash-chained table, plus a counter that climbs forever and signals nothing.
        // The ITP-wiped-storage case this covers is not an attack indicator anyway.
        verify(auditService, never()).log(
            action = eq("REFRESH_DEVICE_MISSING"),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(0.0, meterRegistry.counter("auth_refresh_device_changed").count())

        // Rotation happened, and with nothing presented the existing binding is kept.
        val saved = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(saved.capture())
        assertEquals("device-A", saved.firstValue.deviceId)
    }

    @Test
    fun `changed deviceId is adopted on rotation, not rejected — REFRESH_DEVICE_MISMATCH audit`() {
        // Same rationale: the id is a non-secret bearer string kept in the same
        // storage as the RT, so rejecting on mismatch catches almost no attackers
        // while destroying real sessions. Adopt the presented id so a device that
        // legitimately lost its storage re-binds instead of drifting forever.
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-B"))

        verify(auditService).log(
            action = eq("REFRESH_DEVICE_MISMATCH"),
            actorId = eq(user.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(1.0, meterRegistry.counter("auth_refresh_device_changed").count())

        val saved = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(saved.capture())
        assertEquals("device-B", saved.firstValue.deviceId)
        // The grace marker must follow the id the client will present next.
        // Grace accepts BOTH ids — the adopted one and the binding the racer may
        // still be carrying. Recording only the new one made a benign replay miss
        // grace and revoke the user's entire token family.
        verify(refreshTokenReuseService).markGrace(any(), eq("device-B"), eq("device-A"))
    }

    @Test
    fun `a matching deviceId writes no device audit row and no counter`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"))

        verify(auditService, never()).log(
            action = eq("REFRESH_DEVICE_MISMATCH"),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(0.0, meterRegistry.counter("auth_refresh_device_changed").count())
    }

    @Test
    fun `a lost concurrent rotation of the same RT is reported as a grace race, not a dead session`() {
        // Cold-reload double-fire: the dying document's refresh is still in flight
        // server-side when the new document issues its own. The loser's DELETE matches
        // 0 rows and Hibernate raises StaleState at flush(). That surfaced as 409
        // CONCURRENT_MODIFICATION, which the BFF did not whitelist → cookie deleted →
        // logout. It is the same benign race the grace window exists for: the winner
        // already rotated the cookie, so the client's retry-once recovers.
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        // The winner already removed the row, so the conditional delete matches none.
        // It MUST be reported by row count rather than by letting remove()+flush()
        // raise StaleStateException: Hibernate marks the transaction rollback-only
        // when it does that — regardless of `noRollbackFor` — so this 409 would be
        // replaced by an UnexpectedRollbackException 500 at commit time.
        whenever(refreshTokenRepository.deleteRowById(any())).thenReturn(0)

        assertThrows(RefreshGraceConflictException::class.java) {
            service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"))
        }
        verify(refreshTokenRepository, never()).save(any<RefreshToken>())
        assertEquals(1.0, meterRegistry.counter("auth_refresh_concurrent_rotation").count())
    }

    @Test
    fun `refresh from a different surface than the RT is rejected WITHOUT deleting the RT`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            surface = "MASTER",
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)

        // NOT BadCredentialsException: that maps to 401, which made the BFF delete
        // `qleex_rt` (every scope, incl. the legacy `.qleex.com`-shared one) and signed
        // the user out of EVERY surface. The distinct exception maps to 409
        // REFRESH_SURFACE_MISMATCH so the BFF keeps the cookie.
        assertThrows(RefreshSurfaceMismatchException::class.java) {
            service.refresh(
                RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"),
                requestSurface = AuthSurface.ADMIN,
            )
        }

        // The legitimate (master) session must survive — the RT is NOT deleted.
        verify(refreshTokenRepository, never()).delete(storedToken)
        verify(refreshTokenReuseService, never()).markAsUsed(any(), any())
        verify(auditService).log(
            action = eq("REFRESH_SURFACE_MISMATCH"),
            actorId = eq(user.id),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `refresh from the same surface rotates and carries the surface forward`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            surface = "MASTER",
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(
            RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"),
            requestSurface = AuthSurface.MASTER,
        )

        val saved = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(saved.capture())
        assertEquals("MASTER", saved.firstValue.surface)
        verify(jwtService).generateAccessToken(eq(user), anyOrNull(), eq(AuthSurface.MASTER))
    }

    @Test
    fun `legacy RT with null surface is refreshable and stamped with the request surface`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            surface = null, // pre-V27 row
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(
            RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"),
            requestSurface = AuthSurface.ADMIN,
        )

        val saved = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(saved.capture())
        assertEquals("ADMIN", saved.firstValue.surface) // upgraded on rotation
    }

    @Test
    fun `sessionId carries forward from old token to new token on rotation`() {
        val user = testUser()
        val originalSid = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            sessionId = originalSid,
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"))

        val savedCaptor = argumentCaptor<RefreshToken>()
        verify(refreshTokenRepository).save(savedCaptor.capture())
        assertEquals(originalSid, savedCaptor.firstValue.sessionId)
    }

    @Test
    fun `reuse detection revokes all user tokens AND invalidates outstanding access tokens`() {
        val compromisedUserId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)
        whenever(refreshTokenReuseService.checkReuse(any())).thenReturn(compromisedUserId)

        assertThrows(BadCredentialsException::class.java) {
            service.refresh(RefreshRequestDto(refreshToken = "replayed"))
        }

        verify(refreshTokenRepository).deleteAllByUserId(compromisedUserId)
        // Critical: AT blocklist must fire — otherwise outstanding ATs keep working
        // for ≤15 min after the RT theft is detected (defeats RFC 6749 §10.4).
        verify(accessTokenBlocklistService).revokeAllBefore(compromisedUserId)
        verify(auditService).log(
            action = eq("REFRESH_TOKEN_REUSE_DETECTED"),
            actorId = eq(compromisedUserId),
            entityType = eq("AUTH"),
            entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `non-reused unknown-hash returns generic error without touching blocklist`() {
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)
        whenever(refreshTokenReuseService.checkReuse(any())).thenReturn(null)

        assertThrows(BadCredentialsException::class.java) {
            service.refresh(RefreshRequestDto(refreshToken = "garbage"))
        }

        verify(accessTokenBlocklistService, never()).revokeAllBefore(any())
        verify(refreshTokenRepository, never()).deleteAllByUserId(any())
    }

    @Test
    fun `rotation deletes the old row BEFORE inserting the new one`() {
        // Regression: V68 added a UNIQUE constraint on refresh_tokens.session_id.
        // Hibernate's default action order within a transaction is INSERT → DELETE,
        // so the new RT row (carrying the same session_id by V68 carry-forward)
        // would hit `refresh_tokens_session_id_unique` and roll the whole rotation
        // transaction back with a 500 — every refresh after login failed, F5 logged
        // the user out. The conditional delete issues the statement immediately,
        // landing the DELETE first.
        val user = testUser()
        val originalSid = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            sessionId = originalSid,
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"))

        val inOrder: InOrder = inOrder(refreshTokenRepository)
        inOrder.verify(refreshTokenRepository).deleteRowById(storedToken.id!!)
        inOrder.verify(refreshTokenRepository).save(any<RefreshToken>())
    }

    @Test
    fun `rotation issues a fresh refresh token different from the input`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = null,
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        val result = service.refresh(RefreshRequestDto(refreshToken = "raw"))

        assertNotNull(result.refreshToken)
        assertNotEquals("raw", result.refreshToken, "rotation must mint a new RT, not echo the input")
        assertEquals("at", result.accessToken)
    }

    @Test
    fun `reuse-grace hit (same-device replay in window) rejects WITHOUT family-revocation`() {
        // The benign F5 / multi-tab / retry race: a just-rotated RT is replayed by
        // the same device inside the leeway window. checkGrace short-circuits BEFORE
        // reuse-detection → throws the DISTINCT RefreshGraceConflictException (mapped
        // to 409 REFRESH_GRACE_RETRY, NOT the 401 of terminal failures) so the BFF
        // keeps the rotated cookie. NO family revocation, NO access-token blocklist.
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)
        whenever(refreshTokenReuseService.checkGrace(any(), anyOrNull())).thenReturn(true)

        assertThrows(RefreshGraceConflictException::class.java) {
            service.refresh(RefreshRequestDto(refreshToken = "racing", deviceId = "device-A"))
        }

        verify(refreshTokenReuseService, never()).checkReuse(any())
        verify(refreshTokenRepository, never()).deleteAllByUserId(any())
        verify(accessTokenBlocklistService, never()).revokeAllBefore(any())
        assertEquals(1.0, meterRegistry.counter("auth_refresh_grace_hit").count())
    }

    @Test
    fun `grace miss (window expired or different device) falls through to reuse-revocation`() {
        // checkGrace=false (expired window OR device mismatch) → the existing
        // RFC 6749 §10.4 path runs: definite reuse → revoke family + blocklist.
        val compromisedUserId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(null)
        whenever(refreshTokenReuseService.checkGrace(any(), anyOrNull())).thenReturn(false)
        whenever(refreshTokenReuseService.checkReuse(any())).thenReturn(compromisedUserId)

        assertThrows(BadCredentialsException::class.java) {
            service.refresh(RefreshRequestDto(refreshToken = "stolen", deviceId = "device-B"))
        }

        verify(refreshTokenRepository).deleteAllByUserId(compromisedUserId)
        verify(accessTokenBlocklistService).revokeAllBefore(compromisedUserId)
        assertEquals(1.0, meterRegistry.counter("auth_refresh_reuse_revoked").count())
        assertEquals(0.0, meterRegistry.counter("auth_refresh_grace_hit").count())
    }

    @Test
    fun `successful rotation arms the device-bound grace marker`() {
        val user = testUser()
        val storedToken = RefreshToken(
            user = user,
            tokenHash = "hash",
            deviceId = "device-A",
            expiresAt = Instant.now(clock).plusSeconds(3600),
            createdAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(refreshTokenRepository.findByTokenHash(any())).thenReturn(storedToken)
        whenever(jwtService.generateAccessToken(eq(user), anyOrNull(), anyOrNull())).thenReturn("at")
        whenever(refreshTokenRepository.save(any<RefreshToken>())).thenAnswer { it.arguments[0] }

        service.refresh(RefreshRequestDto(refreshToken = "raw", deviceId = "device-A"))

        verify(refreshTokenReuseService).markAsUsed(any(), any())
        verify(refreshTokenReuseService).markGrace(any(), eq("device-A"), eq("device-A"))
    }
}
