package com.qleex.auth

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Per-user "not-before" timestamp for access tokens.
 *
 * When refresh-token reuse is detected (AuthService.refresh), we call [revokeAllBefore] to
 * record the current time. JwtAuthFilter then rejects any access token whose `iat` is older
 * than that timestamp, effectively invalidating all outstanding tokens for the user without
 * needing to track individual token IDs.
 *
 * TTL equals the access-token lifetime: past that point, any affected token is already
 * naturally expired, so the Redis entry is no longer needed.
 *
 * Redis unavailability is fail-open: the request proceeds (access tokens are short-lived
 * and refresh tokens are already revoked by the reuse-detection path, which fails-closed).
 */
@Service
class AccessTokenBlocklistService(
    private val redisTemplate: StringRedisTemplate,
    private val clock: Clock,
    @Value("\${app.jwt.access-token-expiration}") private val accessTokenExpirationMs: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val prefix = "access:nbf:"
    private val ttl: Duration = Duration.ofMillis(accessTokenExpirationMs)

    /** Revoke every access token for [userId] issued before "now" (epoch millis). */
    fun revokeAllBefore(userId: UUID) {
        val nowMs = clock.millis()
        runCatching {
            redisTemplate.opsForValue().set("$prefix$userId", nowMs.toString(), ttl)
        }.onFailure {
            log.error("SECURITY: failed to write access-token revocation marker for {}: {}", userId, it.message)
        }
    }

    /**
     * Returns true when the token should be rejected — its `iat` is at or before the
     * per-user not-before cutoff. Fail-open on Redis errors.
     */
    fun isRevoked(userId: UUID, tokenIssuedAtMs: Long): Boolean =
        runCatching {
            val cutoff = redisTemplate.opsForValue().get("$prefix$userId")?.toLongOrNull()
                ?: return@runCatching false
            tokenIssuedAtMs <= cutoff
        }.getOrElse {
            log.warn("access-token blocklist lookup failed for {}, allowing: {}", userId, it.message)
            false
        }
}
