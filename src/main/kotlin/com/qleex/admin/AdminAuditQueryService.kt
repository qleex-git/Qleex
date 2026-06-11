package com.qleex.admin

import com.qleex.admin.dto.AuditEventDto
import com.qleex.admin.dto.AuditPageDto
import com.qleex.analytics.query.AuditQueries
import com.qleex.audit.AdminAuditService
import com.qleex.audit.AuditEvent
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

@Service
class AdminAuditQueryService(
    private val auditQueries: AuditQueries,
    private val adminAuditService: AdminAuditService,
) {

    @Transactional(readOnly = true)
    fun listAudit(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        page: Int,
        size: Int,
        actor: User,
        request: HttpServletRequest,
    ): AuditPageDto {
        adminAuditService.logSensitiveRead(
            action = "VIEW_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "list",
        )
        val result = auditQueries.findFiltered(action, actorId, entityType, entityId, from, to, page, size)
        return AuditPageDto(
            items = result.events.map { AuditEventDto.from(it) },
            totalElements = result.totalElements,
            page = result.page,
            size = result.size,
        )
    }

    @Transactional(readOnly = true)
    fun exportAuditRows(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        actor: User,
        request: HttpServletRequest,
    ): List<AuditEvent> {
        adminAuditService.logSensitiveRead(
            action = "EXPORT_AUDIT_LOG", actor = actor, request = request,
            entityType = "AUDIT_LOG", entityId = "export",
        )
        return auditQueries.findForExport(action, actorId, entityType, entityId, from, to)
    }
}
