package com.qleex.auth

import com.qleex.security.ClientIpResolver
import com.qleex.users.SessionMetadataService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import com.qleex.users.repository.RefreshTokenRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Phase C1.1 — extracted from AuthService 1220-LoC monolith.
 *
 * Encapsulates the token-mint primitives shared between initial-login
 * and refresh-rotation paths:
 *   - `generateRawToken()` — 256-bit URL-safe entropy.
 *   - `hashToken()` — SHA-256, used at every persistence + lookup site.
 *   - `saveRefreshToken()` — persist + populate session metadata.
 *   - `populateSessionMetadata()` — best-effort UA + IP-prefix capture.
 *
 * Why isolate these primitives first: they have no dependency on user-
 * lookup, OTP verification, OAuth, or registration logic. Extracting
 * them with no behaviour change lets the next iteration peel
 * `refresh()` and `generateTokens()` off without touching the mint
 * surface again.
 */
@Component
class RefreshTokenIssuer(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
    // Nullable + defaulted to keep positional test fixtures compatible
    // with the AuthService constructor pattern (PR-10).
    private val sessionMetadataService: SessionMetadataService? = null,
    private val clientIpResolver: ClientIpResolver? = null,
    private val requestSurfaceResolver: RequestSurfaceResolver? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val secureRandom = SecureRandom()

    fun generateRawToken(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun hashToken(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(token.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(hash)
    }

    /**
     * Persist a new refresh token row + return the persisted entity so the
     * caller can read the freshly-generated `sessionId` and bake it into the
     * paired access-token's `sid` claim. V68: every RT carries a stable
     * sessionId — see [com.qleex.users.entity.RefreshToken].
     *
     * **Rotation contract** — `inheritSessionId` MUST be supplied by the
     * refresh-rotation path (carrying forward the old RT's sessionId) so
     * the logical session identity stays stable across rotations. Without
     * this, an in-flight AT with the pre-rotation sid would not match any
     * row in `/me/sessions` — and worse, calling `/me/sessions/revoke-other`
     * with a stale sid would delete ALL of the user's RTs (since no row's
     * sid matches the stale one), kicking them out at next AT expiry.
     * Initial-login paths pass null → a fresh sid is minted.
     *
     * Also opportunistically populates `userAgentShort` + `ipPrefix` from the
     * current request via SessionMetadataService. Best-effort: a missing
     * service or absent request context (background callers) leaves the
     * columns null — the row is still listable in /me/sessions, just with
     * "Unknown device" labels.
     */
    fun saveRefreshToken(
        user: User,
        rawToken: String,
        deviceId: String?,
        inheritSessionId: UUID? = null,
        // Surface to bind this RT to. Login paths pass null → resolved from the
        // current request's Host/Origin. The rotation path passes the validated
        // surface forward so a session keeps its surface across rotations. Null
        // result (non-browser / unknown) leaves the column null (legacy-style).
        surface: AuthSurface? = null,
    ): RefreshToken {
        val boundSurface = surface ?: requestSurfaceResolver?.resolveCurrentOrNull()
        val sessionId = inheritSessionId ?: adoptDeviceSession(user, deviceId, boundSurface)
        val saved = refreshTokenRepository.save(
            RefreshToken(
                user = user,
                tokenHash = hashToken(rawToken),
                deviceId = deviceId,
                expiresAt = Instant.now(clock).plusMillis(refreshTokenExpiration),
                sessionId = sessionId,
                surface = boundSurface?.name,
                createdAt = Instant.now(clock),
            ),
        )
        populateSessionMetadata(saved.sessionId)
        return saved
    }

    /**
     * A sign-in on a device+surface that already has a session CONTINUES that
     * session instead of opening a second one: the superseded row is deleted and
     * its `sessionId` carried into the new row.
     *
     * Without this every login minted a fresh sid and left the previous row live —
     * one browser on one day showed 5–6 entries in `/me/sessions`, none of which
     * the user could tell apart, and "revoke this device" had to guess which of
     * them was real. A logical session is (user, device, surface); re-authenticating
     * on the same one is a continuation, not a new session.
     *
     * Scoped by surface because sessions are deliberately isolated per surface
     * (client/master/admin/support each keep their own host-only cookie), and by
     * user so a shared device never merges two people's sessions. With no device id
     * (legacy/non-browser callers) there is nothing to match on — mint a fresh sid.
     *
     * The DELETE is flushed before the caller's INSERT: `refresh_tokens.session_id`
     * is UNIQUE (V68), so the old row must be gone before the new one lands.
     */
    private fun adoptDeviceSession(user: User, deviceId: String?, surface: AuthSurface?): UUID {
        val userId = user.id
        if (deviceId == null || userId == null) return UUID.randomUUID()
        val previous = refreshTokenRepository
            .findByUserIdAndDeviceIdNewestFirst(userId, deviceId)
            .firstOrNull { it.surface == surface?.name }
            ?: return UUID.randomUUID()
        val inherited = previous.sessionId
        refreshTokenRepository.delete(previous)
        refreshTokenRepository.flush()
        log.debug("Re-login on a known device — continuing session {}", inherited)
        return inherited
    }

    /**
     * Best-effort metadata capture from the current request context. Failure
     * to read request attributes (background thread, no servlet) is silently
     * skipped — the row remains in the table with NULL metadata.
     */
    private fun populateSessionMetadata(sessionId: UUID) {
        val service = sessionMetadataService ?: return
        try {
            val attrs = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes
            val request = attrs?.request
            val clientIp = request?.let { clientIpResolver?.resolve(it) }
            val userAgent = request?.getHeader("User-Agent")
            service.recordRefresh(sessionId, userAgent, clientIp)
        } catch (e: Exception) {
            log.warn("populateSessionMetadata failed for sid={}: {}", sessionId, e.message)
        }
    }
}
