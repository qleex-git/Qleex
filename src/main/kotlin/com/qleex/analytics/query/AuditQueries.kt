package com.qleex.analytics.query

import com.qleex.audit.AuditEvent
import jakarta.persistence.EntityManager
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Component
class AuditQueries(private val em: EntityManager) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        // Hard cap on a single CSV export. Rows are loaded into the Hibernate session
        // before the controller streams them, so this is effectively a heap budget:
        // an AuditEvent row is ~1KB on average → 10k = ~10MB. Year-wide queries that
        // would exceed this need to be re-issued with a tighter date range.
        const val EXPORT_MAX_ROWS = 10000
    }

    fun findFiltered(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        q: String?,
        page: Int,
        size: Int,
    ): AuditPageResult {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()
        buildConditions(action, actorId, entityType, entityId, from, to, q, conditions, params)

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
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        q: String?,
    ): List<AuditEvent> {
        val conditions = mutableListOf<String>()
        val params = mutableMapOf<String, Any>()
        buildConditions(action, actorId, entityType, entityId, from, to, q, conditions, params)

        val where = if (conditions.isNotEmpty()) "WHERE ${conditions.joinToString(" AND ")}" else ""

        val query = em.createQuery(
            "SELECT e FROM AuditEvent e $where ORDER BY e.createdAt DESC",
            AuditEvent::class.java,
        )
        params.forEach { (k, v) -> query.setParameter(k, v) }
        query.maxResults = EXPORT_MAX_ROWS
        val rows = query.resultList
        if (rows.size >= EXPORT_MAX_ROWS) {
            log.warn(
                "Audit CSV export hit row cap {} (filters: action={} actorId={} entityType={} entityId={} from={} to={} q={}); user should narrow the date range",
                EXPORT_MAX_ROWS, action, actorId, entityType, entityId, from, to, q,
            )
        }
        return rows
    }

    /**
     * Distinct action values actually present in the log, sorted alphabetically.
     * Backs the audit-page action picker so it reflects reality instead of a
     * hard-coded (and drift-prone) frontend list. Action cardinality is ~150, so
     * an un-paginated DISTINCT scan is cheap (covered by idx_audit_events_action_created_at).
     */
    fun distinctActions(): List<String> =
        em.createQuery("SELECT DISTINCT e.action FROM AuditEvent e ORDER BY e.action", String::class.java)
            .resultList

    /**
     * Shared filter builder for the list + export paths so the two never drift.
     * Free-text [q] matches (case-insensitively, substring) against the text columns
     * action / entityId / reason / requestId / ipAddress. The jsonb `metadata`
     * column is deliberately excluded from `q` (its full payload is surfaced in the
     * row detail view) to keep the query off a jsonb-cast that Postgres would reject.
     */
    private fun buildConditions(
        action: String?,
        actorId: UUID?,
        entityType: String?,
        entityId: String?,
        from: LocalDate?,
        to: LocalDate?,
        q: String?,
        conditions: MutableList<String>,
        params: MutableMap<String, Any>,
    ) {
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
        if (entityId != null) {
            conditions.add("e.entityId = :entityId")
            params["entityId"] = entityId
        }
        if (from != null) {
            conditions.add("e.createdAt >= :fromInstant")
            params["fromInstant"] = from.atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        if (to != null) {
            conditions.add("e.createdAt < :toInstant")
            params["toInstant"] = to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC)
        }
        // Cap the term length: a multi-KB LIKE pattern wastes parse/plan cache without
        // helping selectivity. 200 chars is far beyond any real id / IP / action search.
        val term = q?.trim()?.take(200)
        if (!term.isNullOrEmpty()) {
            conditions.add(
                "(LOWER(e.action) LIKE :q OR LOWER(e.entityId) LIKE :q OR LOWER(e.reason) LIKE :q " +
                    "OR LOWER(e.requestId) LIKE :q OR LOWER(e.ipAddress) LIKE :q)",
            )
            params["q"] = "%${term.lowercase()}%"
        }
    }

    data class AuditPageResult(
        val events: List<AuditEvent>,
        val totalElements: Long,
        val page: Int,
        val size: Int,
    )
}
