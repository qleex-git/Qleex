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
        // The row this one supersedes, when the caller already knows it: the
        // rotation path passes the RT being rotated. Its session-level columns are
        // carried over, for the same reason sessionId is — a rotation and a
        // re-login on a known device both CONTINUE a session rather than start one.
        superseding: RefreshToken? = null,
    ): RefreshToken {
        val boundSurface = surface ?: requestSurfaceResolver?.resolveCurrentOrNull()
        // Login paths discover the superseded row themselves; rotation hands it in.
        val continued = superseding
            ?: if (inheritSessionId == null) adoptDeviceSession(user, deviceId, boundSurface) else null
        val saved = refreshTokenRepository.save(
            RefreshToken(
                user = user,
                tokenHash = hashToken(rawToken),
                deviceId = deviceId,
                expiresAt = Instant.now(clock).plusMillis(refreshTokenExpiration),
                sessionId = inheritSessionId ?: continued?.sessionId ?: UUID.randomUUID(),
                surface = boundSurface?.name,
                // A CONTINUED session keeps its original start time: `/me/sessions`
                // should say when the user actually signed in on this device, not
                // when they last reloaded, and NewDeviceLoginNotifier keys "is this
                // device known" off exactly this — see the repository KDoc for
                // existsDeviceRowCreatedBefore.
                createdAt = continued?.createdAt ?: Instant.now(clock),
                // Carried for the same reason: `/me/sessions` orders by lastUsedAt,
                // so resetting it to NULL would drop a just-continued session to the
                // bottom of the user's own session list.
                lastUsedAt = continued?.lastUsedAt,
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
    private fun adoptDeviceSession(user: User, deviceId: String?, surface: AuthSurface?): RefreshToken? {
        val userId = user.id
        // BLANK is not an identity. Nothing upstream guarantees the id is unique or
        // even non-empty, and treating "" as a device would merge every client that
        // sends it: a laptop login would adopt-and-delete the row a phone created,
        // silently signing the phone out at its next refresh.
        if (deviceId.isNullOrBlank() || userId == null) return null
        val matching = refreshTokenRepository
            .findByUserIdAndDeviceIdNewestFirst(userId, deviceId)
            .filter { it.surface == surface?.name }
        if (matching.isEmpty()) return null

        // Delete EVERY matching row, not just the newest: accounts predating this
        // change carry the 5–6 rows per device that it exists to clean up, and
        // leaving the rest behind would keep /me/sessions noisy forever.
        //
        // Conditional deletes, so a concurrent login on the same device (OTP
        // double-submit, retried request, two tabs finishing a magic link) is
        // DETECTED rather than crashed into: remove()+flush() would raise
        // StaleStateException — poisoning the transaction — or let both inserts
        // race onto the same inherited sid and hit refresh_tokens_session_id_unique.
        // Whoever deletes the newest row owns its session; the loser mints a fresh
        // one, which is the pre-existing behaviour and costs nothing but an extra
        // row.
        val newest = matching.first()
        val ownsNewest = refreshTokenRepository.deleteRowById(
            requireNotNull(newest.id) { "persisted RT must have an id" },
        ) == 1
        matching.drop(1).forEach { stale -> stale.id?.let(refreshTokenRepository::deleteRowById) }
        if (!ownsNewest) {
            log.debug("Concurrent login on the same device — leaving the winner's session alone")
            return null
        }
        log.debug("Re-login on a known device — continuing session {}", newest.sessionId)
        return newest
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
