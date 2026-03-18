package com.qleex.audit

import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.MDC
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper

@Service
class AdminAuditService(
    private val auditService: AuditService,
    private val clientIpResolver: ClientIpResolver,
    private val objectMapper: ObjectMapper,
) {
    fun logDangerousAction(
        action: String,
        actor: User,
        request: HttpServletRequest,
        entityType: String,
        entityId: String,
        reason: String,
        oldValue: String? = null,
        newValue: String? = null,
    ) {
        val metadata = buildMap<String, Any?> {
            put("actorRole", actor.role.name)
            put("method", request.method)
            put("path", request.requestURI)
            if (oldValue != null) put("oldValue", oldValue)
            if (newValue != null) put("newValue", newValue)
        }
        auditService.log(
            action = action,
            actorId = actor.id,
            entityType = entityType,
            entityId = entityId,
            reason = reason,
            requestId = MDC.get("requestId"),
            metadata = objectMapper.writeValueAsString(metadata),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }

    fun logWriteAction(
        action: String,
        actor: User,
        request: HttpServletRequest,
        entityType: String,
        entityId: String,
    ) {
        val metadata = buildMap<String, Any?> {
            put("actorRole", actor.role.name)
            put("method", request.method)
            put("path", request.requestURI)
        }
        auditService.log(
            action = action,
            actorId = actor.id,
            entityType = entityType,
            entityId = entityId,
            requestId = MDC.get("requestId"),
            metadata = objectMapper.writeValueAsString(metadata),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }

    fun logWriteActionWithDetails(
        action: String,
        actor: User,
        request: HttpServletRequest,
        entityType: String,
        entityId: String,
        details: Map<String, Any?> = emptyMap(),
    ) {
        val metadata = buildMap<String, Any?> {
            put("actorRole", actor.role.name)
            put("method", request.method)
            put("path", request.requestURI)
            putAll(details)
        }
        auditService.log(
            action = action,
            actorId = actor.id,
            entityType = entityType,
            entityId = entityId,
            requestId = MDC.get("requestId"),
            metadata = objectMapper.writeValueAsString(metadata),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }

    fun logSensitiveRead(
        action: String,
        actor: User,
        request: HttpServletRequest,
        entityType: String,
        entityId: String,
    ) {
        auditService.log(
            action = action,
            actorId = actor.id,
            entityType = entityType,
            entityId = entityId,
            requestId = MDC.get("requestId"),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }
}
