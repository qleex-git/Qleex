package com.qleex.auth

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.UUID

@Service
class RefreshTokenReuseService(
    private val redisTemplate: StringRedisTemplate,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
    // Reuse-leeway window (Auth0-style "reuse interval"). 0 = kill-switch:
    // markGrace/checkGrace become no-ops → instant revoke-on-reuse (pre-leeway
    // behaviour). See ADR refresh-reuse-leeway + the auth runbook.
    @Value("\${app.jwt.refresh-reuse-leeway-seconds:20}") private val leewaySeconds: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val prefix = "refresh:used:"
    private val gracePrefix = "refresh:grace:"
    private val ttl: Duration = Duration.ofMillis(refreshTokenExpiration)

    /** Sentinel for legacy refresh tokens that carry no device binding. */
    private val nullDevice = "_none_"

    /** Separator between the device ids a grace marker accepts. `|` cannot appear
     *  in a UUIDv4, which is what the client mints (`lib/device-id.ts`). */
    private val deviceSep = "|"

    val leewayEnabled: Boolean get() = leewaySeconds > 0

    init {
        // Fail-fast on misconfiguration: a large window would let a stolen RT be
        // replayed (same device) without family-revocation for that long. Cap at
        // 5 min; 0 disables (kill-switch). Keep in sync with ADR 0013.
        require(leewaySeconds in 0..300) {
            "app.jwt.refresh-reuse-leeway-seconds must be 0..300 seconds (got $leewaySeconds)"
        }
    }

    fun markAsUsed(tokenHash: String, userId: UUID) {
        try {
            redisTemplate.opsForValue().set("$prefix$tokenHash", userId.toString(), ttl)
        } catch (e: Exception) {
            log.error("SECURITY: failed to mark refresh token as used: {}", e.message)
            throw e  // fail-closed: force re-auth rather than allow replay
        }
    }

    fun checkReuse(tokenHash: String): UUID? =
        try {
            redisTemplate.opsForValue().get("$prefix$tokenHash")?.let { UUID.fromString(it) }
        } catch (e: Exception) {
            log.error("SECURITY: refresh token reuse check failed (Redis unavailable), denying refresh: {}", e.message)
            throw org.springframework.security.authentication.BadCredentialsException("Service temporarily unavailable")
        }

    /**
     * Mark a just-rotated token as inside the reuse-grace window, bound to the
     * device it rotated on. A replay by the SAME device within the window is a
     * benign client race (concurrent tabs / network retry / cookie-rotation lag)
     * and is rejected WITHOUT family-revocation (see [checkGrace]).
     *
     * Stores only a `hash → deviceId` marker — NO refresh/access tokens at rest
     * (the rotated token is never echoed back; the racing caller retries with the
     * already-rotated HttpOnly cookie). Best-effort: a write failure must not block
     * rotation, so the exception is swallowed (worst case: a concurrent replay
     * isn't graced and gets the normal, safe rejection).
     */
    fun markGrace(tokenHash: String, vararg deviceIds: String?) {
        if (!leewayEnabled) return
        try {
            // Record EVERY device id this rotation could legitimately be replayed
            // with — the one the RT was bound to AND the one the client just
            // presented. Rotation adopts the presented id, so storing only that one
            // meant a racer still holding the previous id missed grace, fell through
            // to reuse-detection and had the user's ENTIRE token family revoked.
            // The population whose device id is in flux is exactly the one this
            // window exists to protect.
            val ids = deviceIds.map { it ?: nullDevice }.distinct()
            redisTemplate.opsForValue().set(
                "$gracePrefix$tokenHash",
                ids.joinToString(deviceSep),
                Duration.ofSeconds(leewaySeconds),
            )
        } catch (e: Exception) {
            log.warn("grace marker write failed (non-fatal, rotation proceeds): {}", e.message)
        }
    }

    /**
     * True only if [tokenHash] is in the grace window AND was rotated by the SAME
     * device now presenting it. A read error is treated as a cache MISS (false),
     * never as reuse — a transient Redis blip must not escalate into a revocation
     * storm; the caller then falls through to the normal [checkReuse] path.
     */
    fun checkGrace(tokenHash: String, presentedDeviceId: String?): Boolean {
        if (!leewayEnabled) return false
        return try {
            val stored = redisTemplate.opsForValue().get("$gracePrefix$tokenHash") ?: return false
            // Markers written before this field became a list (in-flight during a
            // deploy) hold a single id — splitting a single value yields itself.
            (presentedDeviceId ?: nullDevice) in stored.split(deviceSep)
        } catch (e: Exception) {
            log.warn("grace marker read failed (treated as cache-miss, not reuse): {}", e.message)
            false
        }
    }
}
