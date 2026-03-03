package com.qleex.admin.dto

import com.qleex.audit.AuditEvent
import java.time.Instant
import java.util.UUID

data class AuditEventDto(
    val id: UUID,
    val actorId: UUID?,
    val action: String,
    val entityType: String?,
    val entityId: String?,
    val metadata: String?,
    val ipAddress: String?,
    val createdAt: Instant,
) {
    companion object {
        fun from(e: AuditEvent) = AuditEventDto(
            id = e.id!!,
            actorId = e.actorId,
            action = e.action,
            entityType = e.entityType,
            entityId = e.entityId,
            metadata = e.metadata,
            ipAddress = e.ipAddress,
            createdAt = e.createdAt,
        )
    }
}
