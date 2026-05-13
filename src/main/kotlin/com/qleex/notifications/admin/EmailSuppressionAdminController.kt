package com.qleex.notifications.admin

import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.entity.EmailSuppression
import com.qleex.users.entity.User
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper
import java.time.Instant

/**
 * Admin surface for the local email suppression list. Yandex Postbox has no equivalent
 * `PutSuppressedDestination` / `DeleteSuppressedDestination` API (verified 2026-05-09 and
 * 2026-05-13 against `yandex.cloud/{en,ru}/docs/postbox/`), so the only authoritative store
 * for "addresses we MUST NOT email" is our local `email_suppression` table populated by
 * `PostboxWebhookEventDispatcher` from Bounce / Complaint webhook events.
 *
 *  - `GET  /api/v1/admin/email-suppressions` — paginated list, newest-first.
 *  - `DELETE /api/v1/admin/email-suppressions/{email}` — reactivate. Audits the action with
 *    the original suppression reason in metadata so the forensic trail captures who
 *    overrode reputational guidance and why.
 *
 * Reactivation is reputationally risky — re-sending to a hard-bounced address pollutes the
 * domain sender score with Gmail / Yahoo / Outlook. The endpoint is gated to ADMIN+ (via
 * `MANAGE_EMAIL_SUPPRESSIONS` permission) and audited.
 *
 * Controller delegates ALL data access to [EmailSuppressionService] — no direct repository
 * dependency, no `@Transactional` on controller methods (architecture invariants, enforced
 * by `ArchitectureTest`).
 */
@RestController
@RequestMapping("/api/v1/admin/email-suppressions")
@PreAuthorize("hasAuthority('PERM_MANAGE_EMAIL_SUPPRESSIONS')")
class EmailSuppressionAdminController(
    private val suppressionService: EmailSuppressionService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "50") size: Int,
    ): ResponseEntity<ApiResponse<List<EmailSuppressionAdminDto>>> {
        // Cap at 200 — operator UI rarely needs more per page and an unbounded `size`
        // is a DoS knob otherwise.
        val pageable = PageRequest.of(
            page.coerceAtLeast(0),
            size.coerceIn(1, 200),
            Sort.by(Sort.Direction.DESC, "createdAt"),
        )
        return ResponseEntity.ok(ApiResponse.success(suppressionService.list(pageable).map { it.toDto() }))
    }

    @DeleteMapping("/{email}")
    fun reactivate(
        @PathVariable email: String,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<Unit>> {
        val row = suppressionService.reactivate(email)
            ?: throw NotFoundException("Email suppression not found: ${email.lowercase().trim()}")

        // Audit captures the original reason so dashboards can flag "ADMIN reactivated a
        // HARD_BOUNCE address" as a higher-risk action than reactivating a COMPLAINT (which
        // can be a false positive). Metadata is intentionally short — the row itself is gone
        // after the service call, so this is the only forensic trace left.
        //
        // Serialise via ObjectMapper rather than hand-rolled JSON: bounceSubtype and
        // sourceMessageId originate from Postbox (un-trusted) and have no character
        // restrictions in the DB schema (V45 stores them as plain VARCHAR). A double-quote
        // in either would break naive interpolation and corrupt the audit payload.
        val metadata = objectMapper.writeValueAsString(
            mapOf(
                "reason" to row.reason.name,
                "bounceSubtype" to row.bounceSubtype,
                "sourceMessageId" to row.sourceMessageId,
                "originallySuppressedAt" to row.createdAt.toString(),
            ),
        )
        auditService.log(
            action = "EMAIL_SUPPRESSION_REACTIVATED",
            actorId = actor.id,
            entityType = "EMAIL_SUPPRESSION",
            entityId = row.email,
            metadata = metadata,
            reason = "Admin reactivation via /admin/email-suppressions",
        )
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    private fun EmailSuppression.toDto(): EmailSuppressionAdminDto = EmailSuppressionAdminDto(
        email = email,
        reason = reason.name,
        bounceSubtype = bounceSubtype,
        sourceMessageId = sourceMessageId,
        createdAt = createdAt,
        notes = notes,
    )
}

data class EmailSuppressionAdminDto(
    val email: String,
    val reason: String,
    val bounceSubtype: String?,
    val sourceMessageId: String?,
    val createdAt: Instant,
    val notes: String?,
)
