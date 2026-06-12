package com.qleex.audit

import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Duration

@Service
class AdminAuditService(
    private val auditService: AuditService,
    private val clientIpResolver: ClientIpResolver,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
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
        // De-dup: a dashboard that auto-refetches (or three sections on one page) must not write a
        // row per poll. First read in the window is recorded; repeats within TTL are skipped.
        // Fail-open — if Redis is unavailable, always record (audit completeness wins).
        if (!shouldRecordSensitiveRead(action, actor, entityType, entityId)) return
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

    private fun shouldRecordSensitiveRead(action: String, actor: User, entityType: String, entityId: String): Boolean {
        val key = "sensread:${actor.id}:$action:$entityType:$entityId"
        return try {
            // SET key 1 NX EX 300 → true only when newly set (no entry in the last 5 min).
            redisTemplate.opsForValue().setIfAbsent(key, "1", SENSITIVE_READ_DEDUP_TTL) ?: true
        } catch (e: Exception) {
            log.debug("sensitive-read dedup unavailable, recording anyway: {}", e.message)
            true
        }
    }

    companion object {
        private val SENSITIVE_READ_DEDUP_TTL: Duration = Duration.ofMinutes(5)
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
        reason: String? = null,
    ) {
        val metadata = buildMap<String, Any?> {
            put("actorRole", actor.role.name)
            put("method", request.method)
            put("path", request.requestURI)
        }
        auditService.log(
            action = "SECRET_ROTATED",
            actorId = actor.id,
            entityType = "Secret",
            entityId = kind,
            reason = reason,
            requestId = MDC.get("requestId"),
            metadata = objectMapper.writeValueAsString(metadata),
            ipAddress = clientIpResolver.resolve(request),
            userAgent = request.getHeader("User-Agent"),
        )
    }
}
