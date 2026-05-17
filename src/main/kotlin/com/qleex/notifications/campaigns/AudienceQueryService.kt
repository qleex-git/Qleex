package com.qleex.notifications.campaigns

import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B2 — resolves an [AudienceSpec] into a count + masked-email
 * sample for the admin /preview endpoint.
 *
 * Single source of truth for "who would receive a campaign". The query
 * enforces several unconditional eligibility gates that B1's loose
 * write-time validation does not enforce (see [AudienceSpec] KDoc).
 *
 * Implementation notes:
 *  - **Native SQL** because the query is read-only, dialect-locked
 *    (PostgreSQL `text[]`, `LOWER()`), and Hibernate's JPQL handling of
 *    `IN :coll` with empty/null collections is awkward when filters are
 *    optional. Native gives precise control over `EXISTS` correlated
 *    subqueries used for the four user-state filters.
 *  - **Dynamic builder** — only filter clauses for non-null spec fields
 *    are appended; the rest is a static `WHERE` baseline. This keeps
 *    the EXPLAIN simple for the common "no filters set" preview.
 *  - **No paging on count** — operators want the real number even when
 *    above the cap so they can iterate the filter; the cap is enforced
 *    at the controller / B3 schedule path, not here.
 *  - **Sample limit defaults to 10** — masked emails for sanity check;
 *    not for export. Plan §11.5.
 */
@Service
@Transactional(readOnly = true)
class AudienceQueryService(
    @PersistenceContext private val em: EntityManager,
) {
    /**
     * Resolve [spec] to the full list of eligible user IDs at this
     * moment. Used by B3 `/schedule` inside a SERIALIZABLE TX to
     * snapshot the audience. The returned order is undefined; callers
     * insert into `email_campaign_sends` with their own ordering.
     *
     * Cap is enforced at the controller layer (422 when > cap).
     */
    fun resolve(spec: AudienceSpec): List<UUID> {
        val q = build(spec, "SELECT u.id FROM users u")
        @Suppress("UNCHECKED_CAST")
        val rows = q.resultList as List<Any?>
        return rows.mapNotNull {
            when (it) {
                is UUID -> it
                is String -> UUID.fromString(it)
                else -> null
            }
        }
    }

    /**
     * Returns the eligible-audience size for [spec]. Always exact —
     * does not respect `audienceCap`. Caller decides whether to refuse
     * (B3 /schedule) or warn (B2 /preview).
     */
    fun count(spec: AudienceSpec): Long {
        val q = build(spec, "SELECT COUNT(*) FROM users u")
        return when (val r = q.singleResult) {
            is Number -> r.toLong()
            else -> 0L
        }
    }

    /**
     * Returns up to [limit] masked emails matching [spec]. Order is
     * **hash-randomised** (`ORDER BY md5(u.id::text)`) to defeat the
     * enumeration attack vector where an operator iterates slightly-
     * different filters and observes which first-character changes to
     * narrow down to specific users. The order is stable for a given
     * (spec, user-set), unstable across user-set changes — adequate
     * for sanity-check UX without leaking sequential signups.
     *
     * Emails are masked `a***@example.com` so the preview UI does not
     * leak plaintext PII to the operator browser. The single-character
     * prefix is a conscious trade-off: revealing the first letter
     * helps the operator confirm the right user cohort, while masking
     * the rest matches the 152-ФЗ data-minimisation expectation for
     * preview surfaces.
     */
    fun sampleMaskedEmails(spec: AudienceSpec, limit: Int = 10): List<String> {
        require(limit in 1..50) { "limit must be between 1 and 50, got $limit" }
        val q = build(
            spec,
            """
            SELECT uai.provider_user_id
            FROM users u
            JOIN user_auth_identities uai
              ON uai.user_id = u.id AND uai.provider = 'EMAIL' AND uai.verified = TRUE
            """.trimIndent(),
            extraOrderBy = "ORDER BY md5(u.id::text)",
            extraLimit = limit,
        )
        @Suppress("UNCHECKED_CAST")
        val rows = q.resultList as List<Any?>
        return rows.mapNotNull { it as? String }.map(::maskEmail)
    }

    /**
     * Email masker. `john.doe@example.com` → `j***@example.com`.
     * Exactly one char before `@` degrades to `***@example.com` (no
     * useful prefix to reveal); missing or empty local-part returns
     * `***` (no domain leak).
     */
    internal fun maskEmail(email: String): String {
        val at = email.indexOf('@')
        if (at <= 0) return "***"
        val domain = email.substring(at + 1)
        val first = email[0]
        return if (at == 1) "***@$domain" else "$first***@$domain"
    }

    /**
     * Builds and parameter-binds the query. The query shape pairs the
     * `users` table (or `users JOIN user_auth_identities` for sample
     * mode) with the unconditional WHERE block + conditional clauses
     * driven by [spec].
     */
    private fun build(
        spec: AudienceSpec,
        select: String,
        extraOrderBy: String? = null,
        extraLimit: Int? = null,
    ): jakarta.persistence.Query {
        val sql = StringBuilder(select).append('\n')
        sql.append(
            """
            WHERE u.status = 'ACTIVE'
              AND u.deletion_finalized_at IS NULL
              AND u.role = ANY(CAST(? AS text[]))
              AND EXISTS (
                  SELECT 1 FROM user_auth_identities uai_e
                  WHERE uai_e.user_id = u.id
                    AND uai_e.provider = 'EMAIL'
                    AND uai_e.verified = TRUE
              )
              AND EXISTS (
                  SELECT 1 FROM consent_preferences cp
                  WHERE cp.user_id = u.id AND cp.marketing = 'GRANTED'
              )
              AND NOT EXISTS (
                  SELECT 1 FROM user_auth_identities uai_s
                  JOIN email_suppression es ON LOWER(uai_s.provider_user_id) = es.email
                  WHERE uai_s.user_id = u.id AND uai_s.provider = 'EMAIL'
              )
              AND NOT EXISTS (
                  SELECT 1 FROM notification_category_opt_outs nco
                  WHERE nco.user_id = u.id AND nco.category = 'PROMO_CAMPAIGNS'
              )
            """.trimIndent(),
        )
        val params = mutableListOf<Any>()
        params.add(spec.effectiveRoles().joinToString(prefix = "{", postfix = "}") { it.name })

        spec.registeredAfter?.let {
            sql.append("\n  AND u.created_at > ?")
            params.add(Timestamp.from(it))
        }

        when (spec.hasBookings) {
            true -> sql.append("\n  AND ").append(bookingExistsClause())
            false -> sql.append("\n  AND NOT ").append(bookingExistsClause())
            null -> { /* no filter */ }
        }

        spec.lastBookingAfter?.let {
            sql.append(
                "\n  AND EXISTS (SELECT 1 FROM bookings b_l WHERE b_l.client_id = u.id" +
                    " AND b_l.status != 'CANCELLED' AND b_l.starts_at > ?)",
            )
            params.add(Timestamp.from(it))
        }

        spec.totalBookingsMin?.let {
            require(it >= 0) { "totalBookingsMin must be non-negative, got $it" }
            sql.append(
                "\n  AND (SELECT COUNT(*) FROM bookings b_c" +
                    " WHERE b_c.client_id = u.id AND b_c.status != 'CANCELLED') >= ?",
            )
            params.add(it)
        }

        spec.userIds?.let { ids ->
            require(ids.isNotEmpty()) {
                "userIds must be non-empty when set; use null to disable the filter"
            }
            // Same `text[]` literal trick as effectiveRoles — Postgres parses
            // the {uuid1,uuid2} literal and we CAST to uuid[].
            sql.append("\n  AND u.id = ANY(CAST(? AS uuid[]))")
            params.add(ids.joinToString(prefix = "{", postfix = "}") { it.toString() })
        }

        extraOrderBy?.let { sql.append('\n').append(it) }
        extraLimit?.let { sql.append("\nLIMIT ").append(it) }

        val q = em.createNativeQuery(sql.toString())
        params.forEachIndexed { i, v -> q.setParameter(i + 1, v) }
        return q
    }

    private fun bookingExistsClause(): String =
        "EXISTS (SELECT 1 FROM bookings b_h WHERE b_h.client_id = u.id AND b_h.status != 'CANCELLED')"

    /** Conservative ceiling for [Instant] params bound as `Timestamp` — silences IDE inspections. */
    @Suppress("unused")
    private val maxInstant: Instant = Instant.parse("2099-12-31T23:59:59Z")
}
