package com.qleex.bookings.repository

import com.qleex.clientnotes.dto.MasterClientProjection
import com.qleex.clientnotes.enums.ClientSort
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.data.domain.Page
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Native dynamic-SQL impl of [BookingClientListRepository]. Spring Data composes
 * this into [BookingRepository] by the `<fragment>Impl` naming convention.
 *
 * Correctness notes:
 *  - visits / spend / lastVisit are COMPLETED-only (Postgres FILTER), but a row
 *    EXISTS for any non-CANCELLED booking (parity with `findActiveClientsByMaster*`),
 *    so freshly-logged walk-ins show with 0 completed visits.
 *  - the segment HAVING mirrors `ClientCrmAssembler.computeSegment` EXACTLY
 *    (LAPSED first by last-completed-visit age, else NEW/RETURNING/LOYAL by
 *    completed-visit count) so the SQL filter agrees with the displayed segment.
 *  - the count is `COUNT(*)` over the grouped+HAVING subquery, so totalElements
 *    reflects the post-filter client count (no 2000-row cap, no lying page total).
 */
@Transactional(readOnly = true)
class BookingClientListRepositoryImpl : BookingClientListRepository {

    @PersistenceContext
    private lateinit var entityManager: EntityManager

    override fun findClientListPage(
        masterId: UUID,
        tagId: UUID?,
        q: String?,
        qDigits: String?,
        segment: String?,
        lapsedCutoff: Instant,
        sort: ClientSort,
        page: Int,
        size: Int,
    ): Page<MasterClientProjection> {
        val cv = "COUNT(*) FILTER (WHERE b.status = 'COMPLETED')"
        val lv = "MAX(b.starts_at) FILTER (WHERE b.status = 'COMPLETED')"
        val spend = "COALESCE(SUM(b.service_price_snapshot_kopecks) FILTER (WHERE b.status = 'COMPLETED'), 0)"

        val filters = StringBuilder("WHERE b.master_id = :masterId AND b.status <> 'CANCELLED'")
        if (tagId != null) {
            filters.append(
                " AND EXISTS (SELECT 1 FROM client_tag_assignments cta" +
                    " WHERE cta.master_id = :masterId AND cta.client_id = b.client_id AND cta.tag_id = :tagId)",
            )
        }
        val hasSearch = !q.isNullOrBlank()
        if (hasSearch) {
            filters.append(" AND (LOWER(u.name) LIKE LOWER(:qLike)")
            if (qDigits != null) {
                filters.append(
                    " OR EXISTS (SELECT 1 FROM user_auth_identities i" +
                        " WHERE i.user_id = b.client_id AND i.provider = 'PHONE'" +
                        " AND i.provider_user_id LIKE :qDigitsLike)" +
                        // T1.1 — also match a stub's recorded phone (no identity yet, e.g. imported).
                        " OR (u.stub_phone_e164 IS NOT NULL AND u.stub_phone_e164 LIKE :qDigitsLike)",
                )
            }
            filters.append(")")
        }

        val having = if (segment != null) {
            // `<=` (not `<`) to match ClientCrmAssembler.computeSegment, which flags LAPSED when
            // ChronoUnit.DAYS.between(lastVisit, now) >= 60 — i.e. a visit exactly 60 days ago IS
            // lapsed. A strict `<` would exclude that exact-boundary client from the SQL filter
            // while the CRM card still shows it as LAPSED.
            " HAVING (CASE" +
                " WHEN $lv <= :lapsedCutoff THEN 'LAPSED'" +
                " WHEN $cv = 0 THEN 'NEW'" +
                " WHEN $cv <= 3 THEN 'RETURNING'" +
                " ELSE 'LOYAL' END) = :segment"
        } else {
            ""
        }

        val orderBy = when (sort) {
            ClientSort.LAST_VISIT_DESC -> "MAX(b.starts_at) DESC"
            ClientSort.NAME_ASC -> "LOWER(u.name) ASC NULLS LAST"
            ClientSort.SPEND_DESC -> "$spend DESC"
            ClientSort.RATING_DESC -> "MAX(cn.internal_rating) DESC NULLS LAST"
        }

        val sql = """
            SELECT b.client_id AS clientId, u.name AS clientName, u.avatar_url AS clientAvatarUrl,
                   $cv AS totalVisits, $spend AS totalSpendKopecks, $lv AS lastVisitAt
            FROM bookings b
            JOIN users u ON u.id = b.client_id
            LEFT JOIN client_notes cn ON cn.master_id = :masterId AND cn.client_id = b.client_id
            $filters
            GROUP BY b.client_id, u.name, u.avatar_url
            $having
            ORDER BY $orderBy, b.client_id
        """.trimIndent()

        val countSql = """
            SELECT COUNT(*) FROM (
                SELECT b.client_id
                FROM bookings b
                JOIN users u ON u.id = b.client_id
                $filters
                GROUP BY b.client_id
                $having
            ) grouped
        """.trimIndent()

        val query = entityManager.createNativeQuery(sql)
        val countQuery = entityManager.createNativeQuery(countSql)

        for (qy in listOf(query, countQuery)) {
            qy.setParameter("masterId", masterId)
            if (tagId != null) qy.setParameter("tagId", tagId)
            if (hasSearch) {
                qy.setParameter("qLike", "%${q!!.trim()}%")
                if (qDigits != null) qy.setParameter("qDigitsLike", "%$qDigits%")
            }
            if (segment != null) {
                qy.setParameter("lapsedCutoff", lapsedCutoff)
                qy.setParameter("segment", segment)
            }
        }

        query.firstResult = page * size
        query.maxResults = size

        @Suppress("UNCHECKED_CAST")
        val rows = query.resultList as List<Array<Any?>>
        val content = rows.map { row ->
            MasterClientProjectionRow(
                clientId = uuidOf(row[0]),
                clientName = row[1] as String?,
                clientAvatarUrl = row[2] as String?,
                totalVisits = (row[3] as Number).toLong(),
                totalSpendKopecks = (row[4] as Number).toLong(),
                lastVisitAt = instantOf(row[5]),
            )
        }
        val total = (countQuery.singleResult as Number).toLong()
        return PageImpl(content, PageRequest.of(page, size), total)
    }

    private fun uuidOf(v: Any?): UUID = when (v) {
        is UUID -> v
        else -> UUID.fromString(v.toString())
    }

    private fun instantOf(v: Any?): Instant? = when (v) {
        null -> null
        is Instant -> v
        is java.sql.Timestamp -> v.toInstant()
        is OffsetDateTime -> v.toInstant()
        is java.time.LocalDateTime -> v.toInstant(ZoneOffset.UTC)
        // Fail loud rather than silently returning null: a null lastVisitAt would misclassify the
        // client's segment (NEW vs LAPSED). If a future JDBC driver hands back another temporal type,
        // the integration test surfaces it immediately instead of corrupting CRM data in prod.
        else -> error("Unexpected lastVisitAt SQL type ${v::class.java.name}")
    }

    private data class MasterClientProjectionRow(
        private val clientId: UUID,
        private val clientName: String?,
        private val clientAvatarUrl: String?,
        private val totalVisits: Long,
        private val totalSpendKopecks: Long,
        private val lastVisitAt: Instant?,
    ) : MasterClientProjection {
        override fun getClientId() = clientId
        override fun getClientName() = clientName
        override fun getClientAvatarUrl() = clientAvatarUrl
        override fun getTotalVisits() = totalVisits
        override fun getTotalSpendKopecks() = totalSpendKopecks
        override fun getLastVisitAt() = lastVisitAt
    }
}
