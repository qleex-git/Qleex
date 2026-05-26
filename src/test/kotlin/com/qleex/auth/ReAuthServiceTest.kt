package com.qleex.auth

import com.qleex.security.JwtService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Step-up authentication contract for [ReAuthService]. Two surfaces:
 *  - `requireRecentAuth` — JWT-iat freshness only. Passes within maxAge, throws after.
 *  - `requireStepUp` — recent-auth AND single-use Redis OTP marker. Atomic GETDEL.
 *
 * Atomic GETDEL is the failure mode that prevents marker reuse if intercepted —
 * tested by simulating a parallel call returning null on the second invocation.
 */
class ReAuthServiceTest {

    private val now: Instant = Instant.parse("2026-05-13T12:00:00Z")
    private val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    private val jwtService: JwtService = mock()
    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()

    private lateinit var service: ReAuthService

    private val userId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val token = "eyJhccess.token.here"

    @BeforeEach
    fun setUp() {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        service = ReAuthService(jwtService, redisTemplate, clock)
    }

    // ── requireRecentAuth ──────────────────────────────────────────────────────

    @Test
    fun `requireRecentAuth passes when JWT iat is fresh`() {
        // iat 4 min ago, maxAge = 5 min → pass.
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.minusSeconds(4 * 60).toEpochMilli())
        service.requireRecentAuth(token)  // no throw
    }

    @Test
    fun `requireRecentAuth throws STALE_AUTH when iat too old`() {
        // iat 6 min ago, maxAge default 5 min → throw.
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.minusSeconds(6 * 60).toEpochMilli())
        val ex = assertThrows(ReAuthFailure::class.java) { service.requireRecentAuth(token) }
        assertEquals(ReAuthFailureReason.STALE_AUTH, ex.reason)
    }

    @Test
    fun `requireRecentAuth boundary — exactly maxAge old still passes`() {
        // iat exactly 5 min ago. age == maxAge → not strictly greater → pass.
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.minusSeconds(5 * 60).toEpochMilli())
        service.requireRecentAuth(token, Duration.ofMinutes(5))
    }

    @Test
    fun `requireRecentAuth respects custom maxAge`() {
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.minusSeconds(30).toEpochMilli())
        // 30s ago, maxAge=10s → throw.
        assertThrows(ReAuthFailure::class.java) {
            service.requireRecentAuth(token, Duration.ofSeconds(10))
        }
    }

    // ── requireStepUp ──────────────────────────────────────────────────────────

    @Test
    fun `requireStepUp passes when iat fresh AND marker present`() {
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.toEpochMilli())
        whenever(valueOps.getAndDelete("local:reauth:user:$userId")).thenReturn("123456789")

        service.requireStepUp(token, userId)  // no throw

        // Marker MUST be consumed (atomic GETDEL).
        verify(valueOps).getAndDelete("local:reauth:user:$userId")
    }

    @Test
    fun `requireStepUp throws MISSING_OTP_MARKER when marker absent`() {
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.toEpochMilli())
        whenever(valueOps.getAndDelete("local:reauth:user:$userId")).thenReturn(null)

        val ex = assertThrows(ReAuthFailure::class.java) {
            service.requireStepUp(token, userId)
        }
        assertEquals(ReAuthFailureReason.MISSING_OTP_MARKER, ex.reason)
    }

    @Test
    fun `requireStepUp throws STALE_AUTH before checking marker`() {
        // Pipeline order matters: stale auth is rejected before we even consult Redis.
        // Otherwise an attacker holding only a stolen old token could probe marker
        // existence via timing.
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.minusSeconds(10 * 60).toEpochMilli())

        val ex = assertThrows(ReAuthFailure::class.java) {
            service.requireStepUp(token, userId)
        }
        assertEquals(ReAuthFailureReason.STALE_AUTH, ex.reason)
        verify(valueOps, never()).getAndDelete(any<String>())
    }

    @Test
    fun `requireStepUp single-use — second call after consume fails`() {
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.toEpochMilli())
        // First call: marker present and consumed.
        whenever(valueOps.getAndDelete("local:reauth:user:$userId"))
            .thenReturn("123456789")
            .thenReturn(null) // simulating Redis state after the GETDEL

        service.requireStepUp(token, userId) // 1st: pass

        val ex = assertThrows(ReAuthFailure::class.java) {
            service.requireStepUp(token, userId) // 2nd: fail — marker gone
        }
        assertEquals(ReAuthFailureReason.MISSING_OTP_MARKER, ex.reason)
    }

    // ── markStepUpPassed ───────────────────────────────────────────────────────

    @Test
    fun `markStepUpPassed writes marker with TTL and returns MarkResult(issuedAt + expiresAt)`() {
        val result = service.markStepUpPassed(userId)

        verify(valueOps).set(
            eq("local:reauth:user:$userId"),
            eq(now.toEpochMilli().toString()),
            eq(Duration.ofMinutes(5)),
        )
        assertEquals(now, result.issuedAt)
        // Stage 4 K-H1 — expiresAt is now derived from the TTL, not duplicated
        // at the caller side.
        assertEquals(now.plus(Duration.ofMinutes(5)), result.expiresAt)
    }

    @Test
    fun `markStepUpPassed respects custom TTL`() {
        service.markStepUpPassed(userId, Duration.ofMinutes(2))

        verify(valueOps).set(
            eq("local:reauth:user:$userId"),
            any(),
            eq(Duration.ofMinutes(2)),
        )
    }

    // ── isStepUpAvailable (read-only probe) ────────────────────────────────────

    @Test
    fun `isStepUpAvailable returns true when key exists`() {
        whenever(redisTemplate.hasKey("local:reauth:user:$userId")).thenReturn(true)
        assertTrue(service.isStepUpAvailable(userId))
    }

    @Test
    fun `isStepUpAvailable returns false when key absent`() {
        whenever(redisTemplate.hasKey("local:reauth:user:$userId")).thenReturn(false)
        assertFalse(service.isStepUpAvailable(userId))
    }

    @Test
    fun `isStepUpAvailable null from redis treated as false`() {
        whenever(redisTemplate.hasKey("local:reauth:user:$userId")).thenReturn(null)
        assertFalse(service.isStepUpAvailable(userId))
    }

    // ── Per-user namespacing — markers don't bleed between users ───────────────

    @Test
    fun `marker for one user does not satisfy step-up for another`() {
        val otherUserId = UUID.fromString("00000000-0000-0000-0000-0000000000bb")
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.toEpochMilli())
        whenever(valueOps.getAndDelete("local:reauth:user:$userId")).thenReturn("ts")
        whenever(valueOps.getAndDelete("local:reauth:user:$otherUserId")).thenReturn(null)

        service.requireStepUp(token, userId)  // pass
        assertThrows(ReAuthFailure::class.java) {
            service.requireStepUp(token, otherUserId)  // different user → no marker → fail
        }
    }

    @Test
    fun `JwtException from extractIssuedAtMs translates to STALE_AUTH (not 500)`() {
        // Token expired or malformed — JJWT throws JwtException (or one of its subclasses
        // ExpiredJwtException, MalformedJwtException, SignatureException). Without the
        // try/catch in requireRecentAuth, this would propagate to GlobalExceptionHandler's
        // catch-all handleGeneral → HTTP 500. The wrap rebrands it as ReAuthFailure(STALE_AUTH)
        // → HTTP 401 via the dedicated handler. Pin the contract here.
        whenever(jwtService.extractIssuedAtMs(token))
            .thenThrow(io.jsonwebtoken.ExpiredJwtException(null, null, "expired"))

        val ex = assertThrows(ReAuthFailure::class.java) { service.requireRecentAuth(token) }
        assertEquals(ReAuthFailureReason.STALE_AUTH, ex.reason)
    }

    @Test
    fun `marker key includes environment prefix`() {
        // Verify the env-prefixed key shape so a dev-only Redis instance can never
        // satisfy a step-up for the same user-id in staging/prod (key namespacing).
        val envService = ReAuthService(jwtService, redisTemplate, clock, environment = "staging")
        whenever(jwtService.extractIssuedAtMs(token)).thenReturn(now.toEpochMilli())
        whenever(valueOps.getAndDelete("staging:reauth:user:$userId")).thenReturn("ts")

        envService.requireStepUp(token, userId) // pass

        verify(valueOps).getAndDelete("staging:reauth:user:$userId")
        // Sanity: would NOT match the local-default key.
        verify(valueOps, never()).getAndDelete("local:reauth:user:$userId")
    }
}
