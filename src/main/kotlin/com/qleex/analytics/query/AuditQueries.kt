package com.qleex.analytics.query

import com.qleex.audit.AuditEvent
import jakarta.persistence.EntityManager
import jakarta.persistence.TypedQuery
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Component
class AuditQueries(private val em: EntityManager) {

    fun findFiltered(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        from: LocalDate?,
        to: LocalDate?,
        page: Int,
        size: Int,
    ): AuditPageResult {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()

        if (action != null) {
            conditions.add("e.action = :action")
            params["action"] = action
        }
        if (actorId != null) {
            conditions.add("e.actorId = :actorId")
            params["actorId"] = actorId
        }
        if (entityType != null) {
            conditions.add("e.entityType = :entityType")
            params["entityType"] = entityType
        }
        if (from != null) {
            conditions.add("e.createdAt >= :fromInstant")
            params["fromInstant"] = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        if (to != null) {
            conditions.add("e.createdAt < :toInstant")
            params["toInstant"] = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        }

        val where = if (conditions.isNotEmpty()) "WHERE ${conditions.joinToString(" AND ")}" else ""

        val countQuery = em.createQuery("SELECT COUNT(e) FROM AuditEvent e $where", Long::class.javaObjectType)
        params.forEach { (k, v) -> countQuery.setParameter(k, v) }
        val totalElements = countQuery.singleResult

        val dataQuery = em.createQuery(
            "SELECT e FROM AuditEvent e $where ORDER BY e.createdAt DESC",
            AuditEvent::class.java,
        )
        params.forEach { (k, v) -> dataQuery.setParameter(k, v) }
        dataQuery.firstResult = page * size
        dataQuery.maxResults = size
        val events = dataQuery.resultList

        return AuditPageResult(
            events = events,
            totalElements = totalElements,
            page = page,
            size = size,
        )
    }

    fun findForExport(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        from: LocalDate?,
        to: LocalDate?,
    ): List<AuditEvent> {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()

        if (action != null) {
            conditions.add("e.action = :action")
            params["action"] = action
        }
        if (actorId != null) {
            conditions.add("e.actorId = :actorId")
            params["actorId"] = actorId
        }
        if (entityType != null) {
            conditions.add("e.entityType = :entityType")
            params["entityType"] = entityType
        }
        if (from != null) {
            conditions.add("e.createdAt >= :fromInstant")
            params["fromInstant"] = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        if (to != null) {
            conditions.add("e.createdAt < :toInstant")
            params["toInstant"] = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        }

        val where = if (conditions.isNotEmpty()) "WHERE ${conditions.joinToString(" AND ")}" else ""

        val query = em.createQuery(
            "SELECT e FROM AuditEvent e $where ORDER BY e.createdAt DESC",
            AuditEvent::class.java,
        )
        params.forEach { (k, v) -> query.setParameter(k, v) }
        query.maxResults = 10000 // safety limit
        return query.resultList
    }

    data class AuditPageResult(
        val events: List<AuditEvent>,
        val totalElements: Long,
        val page: Int,
        val size: Int,
    )
}
