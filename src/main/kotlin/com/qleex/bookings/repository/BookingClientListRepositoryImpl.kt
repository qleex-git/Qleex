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
        // T1.2 — visit metrics span COMPLETED bookings ∪ imported_visit; a client appears if they
        // have ANY non-cancelled booking OR an imported visit. `ev` unifies three event streams per
        // client; `agg` rolls them up. last_visit (completed+imported) → displayed value + LAPSED;
        // last_activity (non-cancelled booking + imported) → LAST_VISIT_DESC (just-booked stays on top,
        // T0 parity). For bookings-only data this is identical to the prior COMPLETED-FILTER aggregates.
        val aggCte = """
            WITH ev AS (
                SELECT client_id, service_price_snapshot_kopecks AS price, starts_at AS visit_at, starts_at AS activity_at
                FROM bookings WHERE master_id = :masterId AND status = 'COMPLETED'
                UNION ALL
                SELECT client_id, 0, NULL::timestamptz, starts_at
                FROM bookings WHERE master_id = :masterId AND status NOT IN ('CANCELLED', 'COMPLETED')
                UNION ALL
                SELECT client_id, price_kopecks, starts_at, starts_at
                FROM imported_visit WHERE master_id = :masterId
                UNION ALL
                -- T1.2 — every client THIS master created (imported / name-only stub), so a contact
                -- with no booking and no imported visit still appears (visits=0, sorts last). The
                -- all-NULL activity row is dropped from COUNT/MAX by GROUP BY, so it never disturbs an
                -- active client's aggregates; it only ensures the row exists. Indexed by
                -- idx_users_created_by_master_all (V48).
                SELECT id, 0, NULL::timestamptz, NULL::timestamptz
                FROM users WHERE created_by_master_id = :masterId AND merged_into_user_id IS NULL
            ),
            agg AS (
                SELECT client_id,
                       COUNT(visit_at) AS visits,
                       COALESCE(SUM(price) FILTER (WHERE visit_at IS NOT NULL), 0) AS spend,
                       MAX(visit_at) AS last_visit,
                       MAX(activity_at) AS last_activity
                FROM ev GROUP BY client_id
            )
        """.trimIndent()

        val filters = StringBuilder("WHERE TRUE")
        if (tagId != null) {
            filters.append(
                " AND EXISTS (SELECT 1 FROM client_tag_assignments cta" +
                    " WHERE cta.master_id = :masterId AND cta.client_id = a.client_id AND cta.tag_id = :tagId)",
            )
        }
        val hasSearch = !q.isNullOrBlank()
        if (hasSearch) {
            filters.append(" AND (LOWER(u.name) LIKE LOWER(:qLike)")
            if (qDigits != null) {
                filters.append(
                    " OR EXISTS (SELECT 1 FROM user_auth_identities i" +
                        " WHERE i.user_id = a.client_id AND i.provider = 'PHONE'" +
                        " AND i.provider_user_id LIKE :qDigitsLike)" +
                        // T1.1 — also match a stub's recorded phone (no identity yet, e.g. imported).
                        " OR (u.stub_phone_e164 IS NOT NULL AND u.stub_phone_e164 LIKE :qDigitsLike)",
                )
            }
            filters.append(")")
        }

        // Segment is now a per-row predicate (agg is pre-grouped — no GROUP BY in the outer query).
        // `<=` mirrors ClientCrmAssembler.computeSegment (a visit exactly 60d ago IS lapsed). A NULL
        // last_visit (client with only an upcoming booking, no completed/imported visit) is NOT LAPSED
        // → falls through to visits=0 → NEW.
        val segmentPred = if (segment != null) {
            " AND (CASE" +
                " WHEN a.last_visit <= :lapsedCutoff THEN 'LAPSED'" +
                " WHEN a.visits = 0 THEN 'NEW'" +
                " WHEN a.visits <= 3 THEN 'RETURNING'" +
                " ELSE 'LOYAL' END) = :segment"
        } else {
            ""
        }

        val orderBy = when (sort) {
            ClientSort.LAST_VISIT_DESC -> "a.last_activity DESC NULLS LAST"
            ClientSort.NAME_ASC -> "LOWER(u.name) ASC NULLS LAST"
            ClientSort.SPEND_DESC -> "a.spend DESC"
            ClientSort.RATING_DESC -> "cn.internal_rating DESC NULLS LAST"
        }

        val sql = """
            $aggCte
            SELECT a.client_id AS clientId, u.name AS clientName, u.avatar_url AS clientAvatarUrl,
                   a.visits AS totalVisits, a.spend AS totalSpendKopecks, a.last_visit AS lastVisitAt
            FROM agg a
            JOIN users u ON u.id = a.client_id AND u.merged_into_user_id IS NULL
            LEFT JOIN client_notes cn ON cn.master_id = :masterId AND cn.client_id = a.client_id
            $filters$segmentPred
            ORDER BY $orderBy, a.client_id
        """.trimIndent()

        val countSql = """
            $aggCte
            SELECT COUNT(*) FROM agg a
            JOIN users u ON u.id = a.client_id AND u.merged_into_user_id IS NULL
            $filters$segmentPred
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
