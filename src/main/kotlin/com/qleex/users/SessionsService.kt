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
