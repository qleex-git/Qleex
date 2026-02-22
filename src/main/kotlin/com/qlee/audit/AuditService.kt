package com.qlee.audit

import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AuditService(
    private val auditRepository: AuditRepository,
) {
    fun log(
        action: String,
        actorId: UUID? = null,
        entityType: String? = null,
        entityId: String? = null,
        metadata: String? = null,
        ipAddress: String? = null,
        userAgent: String? = null,
    ) {
        auditRepository.save(
            AuditEvent(
                actorId = actorId,
                action = action,
                entityType = entityType,
                entityId = entityId,
                metadata = metadata,
                ipAddress = ipAddress,
                userAgent = userAgent,
            ),
        )
    }
}
