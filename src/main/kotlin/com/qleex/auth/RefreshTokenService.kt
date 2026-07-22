package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.security.JwtService
import com.qleex.users.repository.RefreshTokenRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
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
     *
     * Device change is NOT terminal (downgraded to a soft signal, see :185): a
     * request presenting a different device id — or omitting it — still rotates,
     * but audits REFRESH_DEVICE_MISMATCH and bumps auth_refresh_device_changed.
     * Hard-revoking on mismatch logged out legitimate users whose device id was
     * cleared (private mode, storage eviction), while a stolen cookie alone never
     * carries the matching device anyway. Cross-SURFACE mismatch is likewise
     * rejected-without-revoke (:203), not a terminal 401.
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

        // Device binding is a DETECTION signal, not a hard gate. OWASP is explicit
        // that binding a session to client properties is "highly recommended" for
        // detection but "cannot be used by web applications to trustingly defend"
        // against session attacks (Session Management Cheat Sheet).
        //
        // Be precise about what that costs us, because the two halves differ:
        //  - ABSENT id. Overwhelmingly a legitimate user who lost client storage:
        //    WebKit ITP caps `document.cookie` cookies at 7 days and wipes
        //    script-writable storage after 7 days without interaction, while the
        //    server-set 30-day `qleex_rt` survives. Rejecting here was an
        //    unrecoverable logout for every returning iOS user, and it is not a
        //    meaningful signal — so it is silent, and the existing binding is kept.
        //  - CHANGED id (non-null → different non-null). Weaker protection than the
        //    old gate, honestly: `qleex_rt` is HttpOnly and server-set while the
        //    device id lives in script-writable storage, so a pure cookie
        //    exfiltration (proxy/CDN log leak, copied browser profile, backup) does
        //    NOT hand the attacker the device id, and the gate did block that. What
        //    it also did was sign out every returning user whose id churned. We keep
        //    the session but record the change: one audit row per rotation where the
        //    id actually changed, plus a counter to alert on.
        //
        // The changed case self-heals (the new id is adopted below), so it fires
        // once — unlike the absent case, which would repeat on every refresh for 30
        // days and drown the append-only audit log in ~2900 rows per affected user.
        if (refreshToken.deviceId != null && dto.deviceId != null && refreshToken.deviceId != dto.deviceId) {
            auditService.log(
                action = "REFRESH_DEVICE_MISMATCH",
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
        // Both ids: rotation ADOPTS the presented one, but a racer replaying this
        // same RT may still be carrying the previous binding. Accepting only one of
        // them turned a benign race into full family revocation.
        refreshTokenReuseService.markGrace(tokenHash, deviceId, refreshToken.deviceId)
        // Capture sessionId BEFORE delete — Hibernate may detach the entity.
        val inheritedSid = refreshToken.sessionId
        // The old row MUST be gone before the INSERT below: the new RT carries the
        // same `session_id` (V68 carry-forward) and `refresh_tokens_session_id_unique`
        // would otherwise roll the whole rotation back with a 500 — every refresh
        // after login failing, page reload logging the user out.
        //
        // A CONDITIONAL delete, not remove()+flush(), because of the concurrent
        // rotation of the same RT (cold-reload double-fire: the dying document's
        // request is still in flight server-side when the new document issues its
        // own). The loser's delete matches 0 rows. remove()+flush() signals that as
        // Hibernate's StaleStateException — and Hibernate marks the JPA transaction
        // ROLLBACK-ONLY when it does, regardless of Spring's `noRollbackFor`, so the
        // 409 below would be swallowed by an UnexpectedRollbackException at commit
        // and the client would see a 500 instead. Asking the DB how many rows
        // matched keeps the transaction healthy and lets us report the race for what
        // it is: benign. The winner has already rotated the cookie; the client's
        // retry picks up the fresh RT.
        val rowsDeleted = refreshTokenRepository.deleteRowById(
            requireNotNull(refreshToken.id) { "persisted RT must have an id" },
        )
        if (rowsDeleted == 0) {
            log.info("Concurrent rotation of the same RT — deferring to the winner")
            meterRegistry.counter("auth_refresh_concurrent_rotation").increment()
            throw RefreshGraceConflictException()
        }

        val rawRefreshToken = issuer.generateRawToken()
        // Carry sessionId forward — logical session identity must be stable
        // across rotations so `isCurrent` + `revoke-other` work correctly
        // (see saveRefreshToken KDoc). Surface is carried forward too so the
        // rotated session keeps its surface binding (don't re-derive — the
        // BFF→backend hop has no Origin).
        val savedRt = issuer.saveRefreshToken(
            user, rawRefreshToken, deviceId, inheritedSid, nextSurface,
            // Rotation CONTINUES this session, so its session-level columns
            // (start time, last-used) carry over — see the parameter's KDoc.
            superseding = refreshToken,
        )

        return TokenResponseDto(
            accessToken = jwtService.generateAccessToken(
                user, savedRt.sessionId, AuthSurface.fromName(savedRt.surface),
            ),
            refreshToken = rawRefreshToken,
        )
    }
}
