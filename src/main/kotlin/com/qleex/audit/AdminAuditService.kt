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

    /**
     * Emits the canonical `SECRET_ROTATED` audit event after an out-of-band
     * rotation (e.g. `yc lockbox version add`). The event lands on the same
     * hash chain as in-app actions, so the forensic trail captures both
     * sides of the rotation procedure described in
     * `docs/secrets-rotation.md`.
     *
     * Metadata always includes `actorRole`/`method`/`path` (matches
     * [logWriteActionWithDetails]); operator-supplied `note` is stored
     * verbatim for context. Entity is `Secret/<KIND>` so the audit query
     * UI can group all rotations of a given secret over time.
     */
    fun logSecretRotation(
        actor: User,
        request: HttpServletRequest,
        kind: String,
        note: String? = null,
    ) {
        val metadata = buildMap<String, Any?> {
            put("actorRole", actor.role.name)
            put("method", request.method)
            put("path", request.requestURI)
            if (!note.isNullOrBlank()) put("note", note)
        }
        auditService.log(
            action = "SECRET_ROTATED",
            actorId = actor.id,
            entityType = "Secret",
            entityId = kind,
            requestId = MDC.get("requestId"),
            metadata = objectMapper.writeValueAsString(metadata),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }
}
