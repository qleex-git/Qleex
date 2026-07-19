package com.qleex.admin

import com.qleex.admin.audit.AuditEventDescriptors
import com.qleex.admin.audit.AuditEventEnricher
import com.qleex.admin.dto.AuditPageDto
import com.qleex.analytics.query.AuditQueries
import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditEvent
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

@Service
class AdminAuditQueryService(
    private val auditQueries: AuditQueries,
    private val adminAuditService: AdminAuditService,
    private val userRepository: UserRepository,
    private val auditEventEnricher: AuditEventEnricher,
) {

    @Transactional(readOnly = true)
    fun listAudit(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        q: String?,
        refKey: String?,
        refId: String?,
        page: Int,
        size: Int,
        actor: User,
        request: HttpServletRequest,
    ): AuditPageDto {
        adminAuditService.logSensitiveRead(
            action = "VIEW_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "list",
        )
        // A metadata-reference pivot ("all events for this client/service/…") uses the jsonb
        // containment path; otherwise the standard column filters apply.
        val result = if (isMetadataRefFilter(refKey, refId)) {
            auditQueries.findByMetadataRef(refKey!!, refId!!, action, from, to, page, size)
        } else {
            auditQueries.findFiltered(action, actorId, entityType, entityId, from, to, q, page, size)
        }

        // Resolve actor display name + role in a single batch query (avoids N+1).
        val actorsById = resolveActors(result.events)

        return AuditPageDto(
            // Read-time humanisation: descriptor titles + batch-resolved reference names.
            items = auditEventEnricher.enrich(result.events, actorsById),
            totalElements = result.totalElements,
            page = result.page,
            size = result.size,
        )
    }

    /**
     * Distinct action values for the filter dropdown. Intentionally NOT logged as a
     * sensitive read: it returns only action *names* (no event data), is fetched on
     * every audit-page mount, and logging it would double the VIEW_AUDIT_LOG noise
     * alongside the meaningful [listAudit] row. Still behind PERM_VIEW_AUDIT_LOG.
     */
    @Transactional(readOnly = true)
    fun listActions(): List<String> = auditQueries.distinctActions()

    @Transactional(readOnly = true)
    fun exportAuditRows(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        q: String?,
        actor: User,
        request: HttpServletRequest,
    ): List<AuditEvent> {
        adminAuditService.logSensitiveRead(
            action = "EXPORT_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "export",
        )
        return auditQueries.findForExport(action, actorId, entityType, entityId, from, to, q)
    }

    /** A metadata-ref pivot applies only for a known ref key + a well-formed UUID id. */
    private fun isMetadataRefFilter(refKey: String?, refId: String?): Boolean =
        refKey != null && refId != null &&
            refKey in AuditEventDescriptors.KNOWN_REF_KEYS &&
            runCatching { UUID.fromString(refId) }.isSuccess

    private fun resolveActors(events: List<AuditEvent>): Map<UUID, User> {
        val actorIds = events.mapNotNull { it.actorId }.toSet()
        if (actorIds.isEmpty()) return emptyMap()
        return userRepository.findAllById(actorIds).associateBy { requireNotNull(it.id) }
    }
}
