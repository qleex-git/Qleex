package com.qleex.auth.identity

import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.UUID

/**
 * Server-issued single-use nonce store for the Stage-4 OAuth `connect`
 * flow. Defends against id_token replay within the provider's TTL
 * (typically ~1h for Google id_tokens).
 *
 * Flow:
 *  1. FE calls `POST /me/identities/connect-nonce` (with bearer auth + step-up).
 *  2. [issue] generates a 32-byte URL-safe random nonce, stores it in Redis
 *     keyed `${env}:identity:connect_nonce:${userId}:${nonce}` with the
 *     configured TTL (5 min default), returns the nonce string.
 *  3. FE passes the nonce to Google Identity Services / AppleID JS via the
 *     `nonce` parameter when opening the picker.
 *  4. Provider echoes the nonce into the id_token's `nonce` claim.
 *  5. FE submits the id_token + nonce to `POST /me/identities/connect/google`.
 *  6. Backend calls [consume] which atomically GETDEL the Redis key —
 *     returns true if it existed (single-use), false otherwise.
 *  7. Backend also asserts `claims.nonce == nonce` (defence in depth — would
 *     catch a token that bypassed our nonce store entirely).
 *
 * **Key scoping** (per-user): the key includes `userId` so a nonce issued
 * for User A cannot be consumed by User B even if the random part collides.
 * Mostly belt-and-braces — collision probability on 32-byte random is
 * negligible — but it bounds the blast radius of any future bug.
 *
 * **Fail-CLOSED on Redis outage**: a Redis exception in [consume] returns
 * false (the connect call is rejected with `IDENTITY_NONCE_INVALID`).
 * Better to reject the connect than to allow it without replay defence.
 */
@Service
class ConnectNonceService(
    private val redisTemplate: StringRedisTemplate,
    private val props: IdentityManagementProperties,
    @Value("\${app.environment:local}") private val environment: String = "local",
) {
    private val rng = SecureRandom()

    /**
     * Generates a fresh nonce + stores it (single-use) keyed on the user.
     * Returns the nonce string for the caller to relay to the OAuth picker.
     */
    fun issue(userId: UUID): String {
        val bytes = ByteArray(NONCE_BYTES)
        rng.nextBytes(bytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        redisTemplate.opsForValue().set(
            key(userId, nonce),
            "1", // value is irrelevant — presence is the signal
            Duration.ofSeconds(props.connectNonceTtlSeconds),
        )
        return nonce
    }

    /**
     * Atomically reads + deletes the nonce for [userId]. Returns true if the
     * nonce was present (caller may proceed with the connect), false if
     * absent (nonce missing, already-consumed, expired, or Redis down →
     * caller rejects with `IDENTITY_NONCE_INVALID`).
     */
    fun consume(userId: UUID, nonce: String): Boolean {
        if (nonce.isBlank()) return false
        return try {
            redisTemplate.opsForValue().getAndDelete(key(userId, nonce)) != null
        } catch (e: org.springframework.dao.DataAccessException) {
            // Stage 4 review K-H3 — catch Spring's Redis exception hierarchy
            // SPECIFICALLY (not bare `Exception`). Programming errors (NPE,
            // ClassCastException) propagate so they're visible in logs and
            // metrics instead of silently masquerading as "fail-CLOSED reject".
            // Fail-CLOSED on real Redis outages: reject the connect rather
            // than skip the replay defence.
            org.slf4j.LoggerFactory.getLogger(ConnectNonceService::class.java)
                .warn("ConnectNonceService.consume Redis error for userId={}, cause={}", userId, e.message)
            false
        }
    }

    private fun key(userId: UUID, nonce: String): String =
        "$environment:identity:connect_nonce:$userId:$nonce"

    private companion object {
        // 32 bytes = 256 bits of entropy = 43 chars base64url. Collision-
        // proof for any realistic concurrent-user count.
        const val NONCE_BYTES = 32
    }
}
