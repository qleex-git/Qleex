package com.qleex.audit

import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class AuditService(
    private val auditRepository: AuditRepository,
) {
    /**
     * Асинхронная запись аудита: не блокирует основной request-поток.
     * Выполняется на virtual thread (через Spring Boot auto-configured executor).
     * Fire-and-forget: аудит сохраняется независимо от результата вызывающей операции.
     */
    @Async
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
