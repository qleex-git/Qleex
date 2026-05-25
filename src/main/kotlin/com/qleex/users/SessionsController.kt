package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.response.ApiResponse
import com.qleex.security.JwtService
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

/**
 * Active-session management surface — Stage 2 of plan snazzy-swinging-river.md.
 *
 * Routes:
 *   GET    /api/v1/app/me/sessions              — list active RT rows for the caller
 *   DELETE /api/v1/app/me/sessions/{id}         — revoke one session (NOT the current)
 *   POST   /api/v1/app/me/sessions/revoke-other — revoke every session except the current
 *
 * **Revocation SLA** (user-decision): single-session revoke deletes the RT row
 * only. The corresponding AT keeps working until its natural expiry (≤15 min
 * to the next refresh, where the missing RT will 401). The frontend MUST
 * communicate this delay honestly («Сеанс будет завершён в течение 15 минут»).
 *
 * **isCurrent** matching uses the `sid` claim from the caller's JWT — set by
 * V68 / [JwtService.generateAccessToken] when a sessionId is passed in.
 * Pre-V68 tokens have no `sid` and will see every row as non-current.
 */
@RestController
@RequestMapping("/api/v1/app/me/sessions")
class SessionsController(
    private val sessionsService: SessionsService,
    private val jwtService: JwtService,
    private val auditService: AuditService,
) {

    @GetMapping
    fun list(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<List<SessionDto>>> {
        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        val currentSid = extractCurrentSid(request)
        val dtos = sessionsService.listForUser(userId).map { rt ->
            SessionDto(
                id = requireNotNull(rt.id) { "persisted RT must have id" },
                sessionId = rt.sessionId,
                userAgent = rt.userAgentShort,
                ipPrefix = rt.ipPrefix,
                lastUsedAt = rt.lastUsedAt,
                createdAt = rt.createdAt,
                isCurrent = currentSid != null && rt.sessionId == currentSid,
            )
        }
        return ResponseEntity.ok(ApiResponse.success(dtos))
    }

    @DeleteMapping("/{id}")
    fun revokeOne(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Nothing?>> {
        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        sessionsService.revokeOne(userId, id, extractCurrentSid(request))
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @PostMapping("/revoke-other")
    fun revokeOther(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<RevokeOtherResponse>> {
        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        val currentSid = extractCurrentSid(request)
        if (currentSid == null) {
            // Audit the rejection so a spray of pre-V68 tokens trying to
            // mass-revoke is visible to anomaly detection (consistent with
            // OTP_VERIFY_FAILED + REFRESH_TOKEN_REUSE_DETECTED patterns).
            auditService.log(
                action = "SESSIONS_REVOKE_REJECTED",
                actorId = userId,
                entityType = "REFRESH_TOKEN",
                reason = "missing_sid_claim",
            )
            throw BadCredentialsException("Current session id missing from token")
        }
        val deleted = sessionsService.revokeOther(userId, currentSid)
        return ResponseEntity.ok(ApiResponse.success(RevokeOtherResponse(revokedCount = deleted)))
    }

    /**
     * Pulls the `sid` claim from the Authorization-bearer JWT. Returns null
     * for pre-V68 tokens (no `sid` claim) or any parse failure.
     */
    private fun extractCurrentSid(request: HttpServletRequest): UUID? {
        val header = request.getHeader("Authorization") ?: return null
        if (!header.startsWith("Bearer ")) return null
        val token = header.removePrefix("Bearer ").trim()
        if (token.isBlank()) return null
        return jwtService.extractSessionId(token)
    }
}

// ── DTOs ───────────────────────────────────────────────────────────────────

/**
 * Public-facing session row. Deliberately omits `tokenHash`, raw `userId`
 * — secret + redundant respectively.
 */
data class SessionDto(
    val id: UUID,
    val sessionId: UUID,
    val userAgent: String?,
    val ipPrefix: String?,
    val lastUsedAt: Instant?,
    val createdAt: Instant,
    val isCurrent: Boolean,
)

data class RevokeOtherResponse(val revokedCount: Int)
