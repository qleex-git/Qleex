package com.qleex.admin.dto

import com.qleex.audit.AuditEvent
import com.qleex.users.entity.User
import java.time.Instant
import java.util.UUID

data class AuditEventDto(
    val id: UUID,
    val actorId: UUID?,
    /** Resolved display name of the actor (null when actor deleted/unknown or system event). */
    val actorName: String?,
    /** Resolved role of the actor (e.g. CLIENT, MASTER, ADMIN) — null when unresolved/system. */
    val actorRole: String?,
    val action: String,
    val entityType: String?,
    val entityId: String?,
    val metadata: String?,
    val ipAddress: String?,
    val userAgent: String?,
    val reason: String?,
    val requestId: String?,
    val createdAt: Instant,
    /** Resolved human sentence for the event; null when no descriptor exists (UI falls back to a mechanical label). */
    val title: String? = null,
    /** UUID references resolved to names, with the raw ids kept for DB lookups/pivots; null when there are none. */
    val resolvedRefs: List<ResolvedRef>? = null,
) {
    companion object {
        /** Bare mapping with no actor resolution (used by the CSV export path). */
        fun from(e: AuditEvent) = from(e, null)

        /** Mapping with an optionally-resolved [actor] for the actorName / actorRole columns. */
        fun from(e: AuditEvent, actor: User?) = AuditEventDto(
            id = e.id!!,
            actorId = e.actorId,
            actorName = actor?.name,
            actorRole = actor?.role?.name,
            action = e.action,
            entityType = e.entityType,
            entityId = e.entityId,
            metadata = e.metadata,
            ipAddress = e.ipAddress,
            userAgent = e.userAgent,
            reason = e.reason,
            requestId = e.requestId,
            createdAt = e.createdAt,
        )
    }
}
