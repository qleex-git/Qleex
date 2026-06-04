package com.qleex.auth

import com.qleex.security.JwtService
import io.jsonwebtoken.JwtException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Step-up authentication primitive for sensitive mutations (email change, payout-account
 * change, 2FA disable, …). Implements **Option A + force-OTP** per
 * `docs/plans/email-system.md` §1.5:
 *
 *  1. **JWT-iat freshness** — caller's access-token must have been issued within
 *     `maxAge` (default 5 min). A 4-min-old session "feels recent" but is not
 *     proof-of-possession on its own; combine with #2 below for high-risk actions.
 *  2. **Fresh-OTP marker** — caller must have completed a deliberate OTP challenge in
 *     the last `markerTtl` (default 5 min). Stored as a single-use Redis key consumed
 *     by the high-risk endpoint.
 *
 * `requireRecentAuth(token, ...)` → JWT iat only. Sufficient for medium-risk surfaces
 * (read-after-write personal data, soft preferences).
 *
 * `requireStepUp(token, userId)` → JWT iat AND a present + unconsumed Redis marker.
 * Required for email-change, password-change, payout-account-change, 2FA-disable.
 *
 * Markers are issued by [markStepUpPassed] from a dedicated `/auth/reauth { otp }`
 * endpoint that re-verifies the user's current phone-OTP or email-OTP. The high-risk
 * endpoint then atomically consumes the marker via [requireStepUp]; second consumption
 * fails — single-use semantics defend against marker reuse if intercepted.
 *
 * Thrown [ReAuthFailure] always maps to HTTP 401 via the global exception handler so
 * the frontend can render a uniform "please re-authenticate" prompt.
 */
@Service
class ReAuthService(
    private val jwtService: JwtService,
    private val redisTemplate: StringRedisTemplate,
    private val clock: Clock = Clock.systemUTC(),
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    /**
     * Verifies the access-token was issued no more than [maxAge] ago. Use for
     * medium-risk endpoints where the user has been demonstrably active recently
     * but a fresh OTP is overkill.
     *
     * Token-parse failures (expired, malformed, wrong-sig) are translated into
     * `ReAuthFailure(STALE_AUTH)` so the caller's response is uniform 401 instead
     * of a 500 with a leaked stack trace. JJWT's exception hierarchy (Expired /
     * Malformed / Signature) all extend [JwtException] — single catch is enough.
     *
     * @throws ReAuthFailure(STALE_AUTH) when iat too old OR when the token is
     *         not a valid signed JWT.
     */
    fun requireRecentAuth(accessToken: String, maxAge: Duration = DEFAULT_RECENT_AUTH) {
        val iat = try {
            jwtService.extractIssuedAtMs(accessToken)
        } catch (_: JwtException) {
            throw ReAuthFailure(ReAuthFailureReason.STALE_AUTH, "Re-authenticate to perform this action")
        }
        val ageMs = clock.millis() - iat
        if (ageMs > maxAge.toMillis()) {
            throw ReAuthFailure(ReAuthFailureReason.STALE_AUTH, "Re-authenticate to perform this action")
        }
    }

    /**
     * Convenience overload that extracts the bearer token from the request — lets gate sites
     * call `reAuthService.requireStepUpFromRequest(request, actorId)` without each re-implementing
     * Authorization-header parsing. Throws [ReAuthFailure] (STALE_AUTH) when the header is
     * missing/blank, matching the uniform 401 contract.
     */
    fun requireStepUpFromRequest(
        request: HttpServletRequest,
        userId: UUID,
        maxAge: Duration = DEFAULT_RECENT_AUTH,
    ) = requireStepUp(bearerToken(request), userId, maxAge)

    private fun bearerToken(request: HttpServletRequest): String {
        val header = request.getHeader("Authorization")
            ?: throw ReAuthFailure(ReAuthFailureReason.STALE_AUTH, "Re-authenticate to perform this action")
        val token = header.removePrefix("Bearer ").trim()
        if (token.isBlank()) {
            throw ReAuthFailure(ReAuthFailureReason.STALE_AUTH, "Re-authenticate to perform this action")
        }
        return token
    }

    /**
     * Strong gate: requires both [requireRecentAuth] AND a fresh-OTP marker for
     * [userId]. The marker is consumed atomically — second invocation in the same
     * 5-minute window fails. Use for email-change, password-change, payout-account
     * mutation, 2FA disable.
     *
     * NOTE: the marker is consumed (GETDEL) before the caller's mutation runs; the gated
     * controller methods are not transactional, so an infra error in the mutation does NOT
     * restore the marker — the user must re-step-up. Accepted trade-off (no Redis-in-tx rollback).
     *
     * @throws ReAuthFailure(STALE_AUTH or MISSING_OTP_MARKER) on either failure.
     */
    fun requireStepUp(
        accessToken: String,
        userId: UUID,
        maxAge: Duration = DEFAULT_RECENT_AUTH,
    ) {
        requireRecentAuth(accessToken, maxAge)
        val key = markerKey(userId)
        // GETDEL atomically reads + deletes, ensuring the marker is single-use even
        // under concurrent step-up attempts. Returns null when the key doesn't exist
        // OR when a parallel call just consumed it.
        val existed = redisTemplate.opsForValue().getAndDelete(key) != null
        if (!existed) {
            throw ReAuthFailure(
                ReAuthFailureReason.MISSING_OTP_MARKER,
                "Re-verify with a fresh OTP to perform this action",
            )
        }
    }

    /**
     * Issued by `/auth/reauth { otp }` after the user re-proves their current
     * phone-OTP or email-OTP. The marker has [ttl] lifetime (5 min default) and is
     * consumed by the next [requireStepUp] call for this user.
     *
     * Returns the timestamp embedded in the marker so the caller can include it in
     * audit metadata.
     */
    /**
     * Result of [markStepUpPassed] — issued-at + actual expires-at so callers
     * can surface a meaningful "step-up valid until X" timestamp without
     * duplicating the TTL constant (Stage 4 review K-H1).
     */
    data class MarkResult(val issuedAt: Instant, val expiresAt: Instant)

    fun markStepUpPassed(userId: UUID, ttl: Duration = DEFAULT_MARKER_TTL): MarkResult {
        val now = clock.instant()
        // Value is the issuance timestamp — useful for forensics if the marker is
        // ever exfiltrated from Redis (tells us *when* the legitimate user re-OTP'd).
        // Key TTL set on the same operation for atomicity.
        redisTemplate.opsForValue().set(
            markerKey(userId),
            now.toEpochMilli().toString(),
            ttl,
        )
        return MarkResult(issuedAt = now, expiresAt = now.plus(ttl))
    }

    /**
     * Pre-check without consuming the marker. Used by health-check / preview endpoints
     * to tell the user "you'd be allowed to do X" without burning the single-use token.
     * Production code paths should use [requireStepUp] instead.
     */
    fun isStepUpAvailable(userId: UUID): Boolean =
        // hasKey is platform-type Boolean! from Java — coerce null (which Spring Data
        // Redis can return on connection error or absence) to false. Defensive: a
        // missing-key probe must never NPE the caller.
        redisTemplate.hasKey(markerKey(userId)) == true

    /**
     * `{env}:reauth:user:{uuid}` — environment prefix prevents marker leakage between
     * dev/staging/prod if Redis is ever shared (e.g. for cost reasons in non-prod
     * environments). `app.environment` is set via Spring profile / env var; defaults
     * to `local`.
     */
    private fun markerKey(userId: UUID): String = "$environment:reauth:user:$userId"

    private companion object {
        val DEFAULT_RECENT_AUTH: Duration = Duration.ofMinutes(5)
        val DEFAULT_MARKER_TTL: Duration = Duration.ofMinutes(5)
    }
}

/**
 * Failure modes surfaced to the global exception handler. Both map to HTTP 401 with
 * a frontend-renderable reason code so the UI can branch ("session stale → re-login"
 * vs "no fresh-OTP marker → trigger OTP modal").
 */
enum class ReAuthFailureReason {
    STALE_AUTH,
    MISSING_OTP_MARKER,
}

class ReAuthFailure(
    val reason: ReAuthFailureReason,
    message: String,
) : RuntimeException(message)
