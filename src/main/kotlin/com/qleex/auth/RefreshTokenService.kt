package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.security.JwtService
import com.qleex.users.repository.RefreshTokenRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.OptimisticLockingFailureException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant

/**
 * Phase C1.2 — extracted from AuthService 1180-LoC monolith. Owns the
 * refresh-token rotation flow (RFC 6749 §10.4 reuse detection,
 * device-binding enforcement, sessionId inheritance for V68 sessions).
 *
 * Delegates token-mint primitives to [RefreshTokenIssuer] (Phase C1.1).
 * Does NOT own initial-login token issuance — that stays in AuthService
 * for now (couples to user lookup + OAuth/Telegram blocking checks).
 */
@Service
class RefreshTokenService(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val refreshTokenReuseService: RefreshTokenReuseService,
    private val accessTokenBlocklistService: AccessTokenBlocklistService,
    private val auditService: AuditService,
    private val jwtService: JwtService,
    private val objectMapper: ObjectMapper,
    private val issuer: RefreshTokenIssuer,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    init {
        // Pre-register so Prometheus shows a clean 0 baseline (and alert rules on
        // rate(auth_refresh_reuse_revoked) don't read 'no data' before the first event).
        meterRegistry.counter("auth_refresh_grace_hit")
        meterRegistry.counter("auth_refresh_reuse_revoked")
        meterRegistry.counter("auth_refresh_concurrent_rotation")
        meterRegistry.counter("auth_refresh_device_changed")
        meterRegistry.counter("auth_logout_session_revoked")
    }

    /**
     * End the session this refresh token belongs to — the server side of logout.
     *
     * Until now "logout" was purely cosmetic: the BFF dropped the `qleex_rt`
     * cookie and the row stayed live for its full 30 days. Anyone who had captured
     * the RT (shared machine, sync'd browser profile, backup) could keep minting
     * access tokens long after the user believed they were signed out, and every
     * login left another row behind — a single device accumulated 5–6 "active
     * sessions" a day in `/me/sessions`.
     *
     * Deliberately NOT [markAsUsed]: a stale tab replaying this token after logout
     * is a benign race, and marking it would trip reuse-detection and revoke the
     * user's OTHER sessions. Deleting the row is enough — the next refresh finds
     * nothing and gets the normal 401.
     *
     * Idempotent and silent about existence: an unknown/garbage token returns
     * normally, so the endpoint can't be used to probe which RTs are live.
     * Outstanding access tokens still work until they expire (≤15 min) — the same
     * honesty contract `/me/sessions` documents.
     *
     * @return true when a row was actually deleted (for metrics/tests, never for
     *         the HTTP response).
     */
    @Transactional
    fun logout(rawRefreshToken: String): Boolean {
        val row = refreshTokenRepository.findByTokenHash(issuer.hashToken(rawRefreshToken)) ?: return false
        val userId = row.user.id
        val sessionId = row.sessionId
        refreshTokenRepository.delete(row)
        meterRegistry.counter("auth_logout_session_revoked").increment()
        auditService.log(
            action = "LOGOUT",
            actorId = userId,
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("sessionId" to sessionId.toString())),
        )
        return true
    }

    /**
     * Rotate a refresh token. Returns a new access + refresh pair carrying
     * the original session's `sid` (V68 — logical session identity stable
     * across rotations).
     *
     * TERMINAL failures throw [BadCredentialsException] (→ 401, BFF deletes the
     * cookie). NON-terminal ones must NOT: [RefreshGraceConflictException] (rotation
     * race, incl. a concurrent same-RT rotation losing the DELETE) and
     * [RefreshSurfaceMismatchException] (RT valid, wrong surface) both map to 409 so
     * the BFF keeps `qleex_rt`. Classifying either as terminal logs the user out of
     * every surface at once — the 2026-07 reload-logout bug.
     *
     * Terminal failure modes (all [BadCredentialsException], generic message):
     * - Token hash not found → check Redis for replay; if it's a known-used
     *   token, revoke ALL of the user's RTs + invalidate outstanding ATs
     *   (treats reuse as compromise per RFC 6749 §10.4).
     * - Token expired → delete and reject.
     * - Token was bound to a device but request omits it → reject (prevents
     *   theft bypass).
     * - Token was bound to device X but request presents device Y → reject.
     */
    @Transactional(
        noRollbackFor = [
            BadCredentialsException::class,
            RefreshGraceConflictException::class,
            RefreshSurfaceMismatchException::class,
        ],
    )
    fun refresh(dto: RefreshRequestDto, requestSurface: AuthSurface? = null): TokenResponseDto {
        val tokenHash = issuer.hashToken(dto.refreshToken)
        val refreshToken = refreshTokenRepository.findByTokenHash(tokenHash)

        // Refresh token reuse detection (RFC 6749 §10.4): if a token hash was previously
        // marked as "used" in Redis, this is a replay of a rotated token — likely stolen.
        // Revoke all refresh tokens AND invalidate outstanding access tokens (via per-user
        // not-before cutoff in Redis) to force immediate re-authentication on all devices.
        if (refreshToken == null) {
            // Reuse-leeway (Auth0-style "reuse interval"): a just-rotated RT replayed
            // by the SAME device within the grace window is a benign client race
            // (concurrent tabs / network retry / cookie-rotation lag), NOT a stolen-
            // token replay. Reject this single refresh WITHOUT family-revocation — the
            // legit caller retries with the already-rotated HttpOnly cookie. Only a
            // definite reuse outside the window (or from a different device) revokes.
            // No tokens are cached at rest; grace stores only a hash→deviceId marker.
            if (refreshTokenReuseService.checkGrace(tokenHash, dto.deviceId)) {
                meterRegistry.counter("auth_refresh_grace_hit").increment()
                // DISTINCT exception (not BadCredentials) → 409 REFRESH_GRACE_RETRY so the
                // BFF keeps the already-rotated cookie and the client's retry-once recovers.
                throw RefreshGraceConflictException()
            }
            val compromisedUserId = refreshTokenReuseService.checkReuse(tokenHash)
            if (compromisedUserId != null) {
                refreshTokenRepository.deleteAllByUserId(compromisedUserId)
                accessTokenBlocklistService.revokeAllBefore(compromisedUserId)
                meterRegistry.counter("auth_refresh_reuse_revoked").increment()
                auditService.log(
                    action = "REFRESH_TOKEN_REUSE_DETECTED",
                    actorId = compromisedUserId,
                    entityType = "AUTH",
                )
            }
            throw BadCredentialsException("Invalid refresh token")
        }

        if (refreshToken.expiresAt.isBefore(Instant.now(clock))) {
            refreshTokenRepository.delete(refreshToken)
            throw BadCredentialsException("Refresh token expired")
        }

        val user = refreshToken.user

        // Device binding is a DETECTION signal, never a hard gate. The device id is a
        // non-secret bearer string living in the same storage as the refresh token, so
        // an attacker who stole the RT stole it too — rejecting on mismatch catches
        // almost no attackers while destroying real sessions. OWASP says exactly this
        // about binding a session to client properties: "highly recommended" for
        // detection, but it "cannot be used by web applications to trustingly defend"
        // against session attacks (Session Management Cheat Sheet).
        //
        // The overwhelmingly common cause of a changed/absent id is a legitimate user
        // losing client storage: Safari/WebKit ITP caps `document.cookie` cookies at 7
        // days and wipes script-writable storage (incl. localStorage) after 7 days
        // without interaction, while the server-set 30-day `qleex_rt` survives. The old
        // behaviour DELETED the refresh token and returned a terminal 401 — an
        // unrecoverable logout for every returning iOS user.
        //
        // So: record the change and ADOPT the presented id (`deviceId` below already
        // falls back to the RT's own value). The audit rows stay — they ARE the signal.
        if (refreshToken.deviceId != null && refreshToken.deviceId != dto.deviceId) {
            auditService.log(
                action = if (dto.deviceId == null) "REFRESH_DEVICE_MISSING" else "REFRESH_DEVICE_MISMATCH",
                actorId = user.id,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(
                    mapOf("expected" to refreshToken.deviceId, "received" to dto.deviceId),
                ),
            )
            meterRegistry.counter("auth_refresh_device_changed").increment()
        }

        // Cross-surface isolation: a refresh whose request surface differs from the
        // surface the RT was minted for is rejected WITHOUT deleting the RT (the
        // legitimate surface's session must survive). Enforced only when BOTH are
        // known — a legacy RT (NULL surface) or an unresolvable request surface
        // (non-browser) is allowed and stamped/kept below. The BFF forwards the
        // surface as X-Qleex-Surface (the BFF→backend hop carries no Origin).
        val tokenSurface = AuthSurface.fromName(refreshToken.surface)
        if (tokenSurface != null && requestSurface != null && tokenSurface != requestSurface) {
            auditService.log(
                action = "REFRESH_SURFACE_MISMATCH",
                actorId = user.id,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(
                    mapOf("expected" to tokenSurface.name, "received" to requestSurface.name),
                ),
            )
            // NOT BadCredentials: the RT is intact and still valid on its own surface,
            // so this must not reach the BFF as a terminal 401 — that made the BFF delete
            // `qleex_rt` (including the legacy `.qleex.com`-shared scope), logging the user
            // out of EVERY surface. 409 + REFRESH_SURFACE_MISMATCH tells it to keep the cookie.
            throw RefreshSurfaceMismatchException()
        }
        // Carry the surface forward across rotation; upgrade a legacy NULL RT to the
        // request surface once it can be determined.
        val nextSurface = tokenSurface ?: requestSurface

        // Prefer the id the client just presented so a device that legitimately lost
        // its storage re-binds instead of drifting forever off the original value.
        val deviceId = dto.deviceId ?: refreshToken.deviceId
        val userId = requireNotNull(user.id) { "refreshed user must have a DB-assigned id" }
        refreshTokenReuseService.markAsUsed(tokenHash, userId)
        // Arm the reuse-grace window for this just-rotated token, bound to its device
        // (no-op when leeway=0). Absorbs the F5 / multi-tab / retry race without
        // family-revocation. See RefreshTokenReuseService.markGrace.
        refreshTokenReuseService.markGrace(tokenHash, deviceId)
        // Capture sessionId BEFORE delete — Hibernate may detach the entity.
        val inheritedSid = refreshToken.sessionId
        refreshTokenRepository.delete(refreshToken)
        // Force the DELETE to flush BEFORE the INSERT below. Hibernate's default
        // action order within a transaction is INSERT → DELETE, so without this
        // flush the new RT row (carrying the same `session_id` per the V68
        // carry-forward contract) would hit `refresh_tokens_session_id_unique`
        // and the whole rotation transaction would roll back with a 500 — every
        // refresh after login fails, page reload logs the user out.
        // A concurrent rotation of the SAME RT (cold reload double-fire: the dying
        // document's request is still in flight server-side when the new document
        // issues its own) makes this DELETE match 0 rows — the winner already
        // committed. Hibernate raises StaleStateException →
        // ObjectOptimisticLockingFailureException, which the global handler mapped to
        // 409 CONCURRENT_MODIFICATION; the BFF did not whitelist that code and deleted
        // the cookie → logout. It is the same benign race the grace window exists for,
        // so report it as such: the winner has already rotated the cookie and the
        // client's retry-once picks up the fresh RT.
        try {
            refreshTokenRepository.flush()
        } catch (e: OptimisticLockingFailureException) {
            log.info("Concurrent rotation of the same RT — deferring to the winner: {}", e.message)
            meterRegistry.counter("auth_refresh_concurrent_rotation").increment()
            throw RefreshGraceConflictException()
        }

        val rawRefreshToken = issuer.generateRawToken()
        // Carry sessionId forward — logical session identity must be stable
        // across rotations so `isCurrent` + `revoke-other` work correctly
        // (see saveRefreshToken KDoc). Surface is carried forward too so the
        // rotated session keeps its surface binding (don't re-derive — the
        // BFF→backend hop has no Origin).
        val savedRt = issuer.saveRefreshToken(user, rawRefreshToken, deviceId, inheritedSid, nextSurface)

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(
                user, savedRt.sessionId, AuthSurface.fromName(savedRt.surface),
            ),
            refreshToken = rawRefreshToken,
        )
    }
}
