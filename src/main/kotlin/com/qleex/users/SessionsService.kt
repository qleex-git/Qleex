package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * Service layer for the /me/sessions surface. Keeps the controller thin
 * (architecture-rule: controllers don't depend on repositories and don't
 * carry method-level @Transactional).
 *
 * ## Revoke latency — accepted AT-expiry window
 * revokeOne / revokeOther delete the refresh-token row(s), which immediately
 * stops the session from being *renewed*. They deliberately do NOT blocklist the
 * revoked session's already-issued access token: an AT minted for that session
 * stays valid until its natural expiry (15 min client / 5 min staff). We don't
 * wire AccessTokenBlocklistService here because it is per-user, not per-session —
 * blocklisting would also kill the caller's own current session. The exposure is
 * bounded to one AT lifetime and is an accepted trade for v1. Closing it fully
 * requires a sid-keyed (per-session) blocklist; until then the reuse-detection
 * path in RefreshTokenService remains the only AT-blocklist trigger.
 */
@Service
class SessionsService(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val auditService: AuditService,
) {

    fun listForUser(userId: UUID): List<RefreshToken> =
        refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(userId)

    /**
     * Delete one RT row owned by [userId]. Rejects if the row's sessionId
     * matches [currentSessionId] (callers should use /logout instead).
     */
    @Transactional
    fun revokeOne(userId: UUID, rowId: UUID, currentSessionId: UUID?) {
        val rt = refreshTokenRepository.findById(rowId).orElse(null)
            ?: throw NotFoundException("Session not found")
        // Prevent cross-user revoke (DB-id guessing).
        if (rt.user.id != userId) throw NotFoundException("Session not found")
        if (currentSessionId != null && rt.sessionId == currentSessionId) {
            throw BusinessRuleException("Use /logout to end the current session")
        }
        refreshTokenRepository.delete(rt)
        auditService.log(
            action = "SESSION_REVOKED",
            actorId = userId,
            entityType = "REFRESH_TOKEN",
            entityId = rt.sessionId.toString(),
        )
    }

    /** Delete every RT for [userId] except the one identified by [currentSessionId]. */
    @Transactional
    fun revokeOther(userId: UUID, currentSessionId: UUID): Int {
        val deleted = refreshTokenRepository.deleteByUserIdExceptSession(userId, currentSessionId)
        auditService.log(
            action = "SESSIONS_REVOKED_OTHER",
            actorId = userId,
            entityType = "REFRESH_TOKEN",
            entityId = currentSessionId.toString(),
            metadata = """{"deleted":$deleted}""",
        )
        return deleted
    }
}
