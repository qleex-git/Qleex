package com.qleex.audit

import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AuditService(
    private val auditRepository: AuditRepository,
) {
    /**
     * F16: routed through the bounded `auditExecutor` (see AsyncConfig).
     * The hash-chain advisory lock serialises INSERTs at the DB level; the
     * bounded executor + CALLER_RUNS rejection prevents JVM-side queue
     * blow-up + HikariCP saturation by giving the caller back-pressure.
     */
    @Async("auditExecutor")
    fun log(
        action: String,
        actorId: UUID? = null,
        entityType: String? = null,
        entityId: String? = null,
        metadata: String? = null,
        ipAddress: String? = null,
        userAgent: String? = null,
        reason: String? = null,
        requestId: String? = null,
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
                reason = reason,
                requestId = requestId,
            ),
        )
    }
}
