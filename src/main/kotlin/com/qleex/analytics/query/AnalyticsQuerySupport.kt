package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

/**
 * Shared query primitives for all analytics domain query classes.
 * Eliminates duplicated period/delta/timeline logic across the codebase.
 */
open class AnalyticsQuerySupport(
    protected val em: EntityManager,
) {
    companion object {
        private val ALLOWED_TABLES = setOf(
            "users", "bookings", "master_profiles", "master_services",
            "support_tickets", "payments", "audit_events", "promo_codes",
            "promo_usages", "gift_cards", "salon_masters", "salons",
            "recurring_bookings", "reviews", "favorites", "analytics_events",
        )
        private val ALLOWED_COLUMNS = setOf(
            "created_at", "updated_at", "completed_at", "starts_at", "ends_at",
            "captured_at", "amount_kopecks", "captured_amount_kopecks", "status", "cancelled_by",
            "service_price_snapshot_kopecks", "discount_amount_kopecks", "gift_card_amount_kopecks",
            "contact_kind", // T1.1 — exclude master-created STUB contacts from user-base counts
        )
        private val ALLOWED_ORDER_COLUMNS = setOf(
            "total_revenue", "booking_count", "avg_rating", "client_count",
            "total_bookings", "revenue", "count", "cnt", "gmv", "gross",
        )
        private val ALLOWED_TIEBREAKER_COLUMNS = setOf(
            "master_id", "client_id", "service_id", "salon_id", "id", "ms.name", "q", "mp.id",
        )
    }

    private fun requireTable(table: String) {
        require(table in ALLOWED_TABLES) { "Disallowed table: $table" }
    }

    protected fun requireColumn(column: String) {
        require(column in ALLOWED_COLUMNS) { "Disallowed column: $column" }
    }

    /**
     * Validates that an extraWhere clause contains only safe patterns:
     * column names from [ALLOWED_COLUMNS], positional parameters (?N), comparison operators,
     * logical operators, parentheses, and quoted uppercase-only enum literals (e.g. status = 'CAPTURED').
     * Rejects anything that could be SQL injection, including column names not in the allowlist.
     */
    internal fun requireSafeExtraWhere(extraWhere: String) {
        if (extraWhere.isBlank()) return
        val logicOnlyPattern = Regex("""^[\s()ANDORNOT]+$""", RegexOption.IGNORE_CASE)
        val comparisonPattern = Regex("""^([a-z_.]+)\s*(=|<>|!=|<=|>=|<|>)\s*\?\d+$""", RegexOption.IGNORE_CASE)
        // Allows column = 'ENUM_VALUE' where value is uppercase letters and underscores only.
        // Used by MoneyAggregation: status = 'CAPTURED', status = 'REFUNDED', etc.
        val enumLiteralPattern = Regex("""^([a-z_.]+)\s*(=|<>|!=)\s*'[A-Z_]+'$""")
        val nullPattern = Regex("""^([a-z_.]+)\s+IS\s+(?:NOT\s+)?NULL$""", RegexOption.IGNORE_CASE)
        val inPattern = Regex("""^([a-z_.]+)\s+IN\s*\([?\d,\s]+\)$""", RegexOption.IGNORE_CASE)

        // Split on AND/OR, validate each clause individually.
        val clauses = extraWhere.split(Regex("\\bAND\\b|\\bOR\\b", RegexOption.IGNORE_CASE))
        for (clause in clauses) {
            var trimmed = clause.trim()
            // Strip balanced outer parens repeatedly: `((x = ?1))` -> `x = ?1`.
            while (trimmed.length >= 2 && trimmed.startsWith("(") && trimmed.endsWith(")")) {
                trimmed = trimmed.substring(1, trimmed.length - 1).trim()
            }
            if (trimmed.isBlank()) continue

            val col = when {
                logicOnlyPattern.matches(trimmed) -> null
                comparisonPattern.matches(trimmed) -> comparisonPattern.find(trimmed)!!.groupValues[1]
                enumLiteralPattern.matches(trimmed) -> enumLiteralPattern.find(trimmed)!!.groupValues[1]
                nullPattern.matches(trimmed) -> nullPattern.find(trimmed)!!.groupValues[1]
                inPattern.matches(trimmed) -> inPattern.find(trimmed)!!.groupValues[1]
                else -> throw IllegalArgumentException("extraWhere clause contains disallowed pattern: '$trimmed'")
            }
            if (col != null) {
                require(col in ALLOWED_COLUMNS) { "extraWhere contains disallowed column: '$col'" }
            }
        }
    }

    protected fun queryLong(sql: String, vararg params: Any): Long {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as Number).toLong()
    }

    protected fun queryDoubleOrNull(sql: String, vararg params: Any): Double? {
        val q = em.createNativeQuery(sql)
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        return (q.singleResult as? Number)?.toDouble()
    }

    protected fun countInPeriod(table: String, period: AnalyticsPeriod, extraWhere: String = ""): Long {
        requireTable(table)
        requireSafeExtraWhere(extraWhere)
        val where = "WHERE created_at >= ?1 AND created_at < ?2${if (extraWhere.isNotBlank()) " AND $extraWhere" else ""}"
        return queryLong("SELECT COUNT(*) FROM $table $where", period.fromInstant, period.toInstant)
    }

    protected fun countInComparison(table: String, period: AnalyticsPeriod, extraWhere: String = ""): Long {
        requireTable(table)
        requireSafeExtraWhere(extraWhere)
        val where = "WHERE created_at >= ?1 AND created_at < ?2${if (extraWhere.isNotBlank()) " AND $extraWhere" else ""}"
        return queryLong("SELECT COUNT(*) FROM $table $where", period.comparisonFromInstant, period.fromInstant)
    }

    /**
     * Zero-filled daily timeline: returns a value for every date in the period,
     * filling gaps with 0.
     */
    protected fun zeroFilledTimeline(
        rawData: List<Pair<LocalDate, Long>>,
        period: AnalyticsPeriod,
    ): List<Pair<LocalDate, Long>> {
        val dataMap = rawData.toMap()
        val result = mutableListOf<Pair<LocalDate, Long>>()
        var date = period.from
        val endExclusive = period.to.plusDays(1)
        while (date.isBefore(endExclusive)) {
            result.add(date to (dataMap[date] ?: 0L))
            date = date.plusDays(1)
        }
        return result
    }

    protected fun statusBreakdown(
        table: String,
        period: AnalyticsPeriod,
        timestampCol: String = "created_at",
    ): Map<String, Long> {
        requireTable(table)
        requireColumn(timestampCol)
        val rows = em.nativeQueryRows(
            """
            SELECT status, COUNT(*) FROM $table
            WHERE $timestampCol >= ?1 AND $timestampCol < ?2
            GROUP BY status
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )
        return rows.associate { it[0] as String to (it[1] as Number).toLong() }
    }

    protected fun sumKopecksInPeriod(
        column: String,
        timestampColumn: String,
        period: AnalyticsPeriod,
        extraWhere: String = "",
    ): Long {
        requireColumn(column)
        requireColumn(timestampColumn)
        requireSafeExtraWhere(extraWhere)
        val where = "WHERE $timestampColumn >= ?1 AND $timestampColumn < ?2${if (extraWhere.isNotBlank()) " AND $extraWhere" else ""}"
        return queryLong(
            "SELECT COALESCE(SUM($column), 0) FROM payments $where",
            period.fromInstant, period.toInstant,
        )
    }

    protected fun topN(
        sql: String,
        n: Int,
        vararg params: Any,
    ): List<Array<Any?>> {
        @Suppress("UNCHECKED_CAST")
        val q = em.createNativeQuery("$sql LIMIT ?${params.size + 1}")
        params.forEachIndexed { i, p -> q.setParameter(i + 1, p) }
        q.setParameter(params.size + 1, n)
        @Suppress("UNCHECKED_CAST")
        return q.resultList as List<Array<Any?>>
    }

    /**
     * Top-N query with enforced stable tie-breaking.
     * Appends ORDER BY [orderByMetric] DESC, [tiebreakerId] ASC, LIMIT n.
     */
    protected fun topNStable(
        selectAndFrom: String,
        orderByMetric: String,
        tiebreakerId: String,
        n: Int = MetricDefinitions.DEFAULT_TOP_N,
        vararg params: Any,
    ): List<Array<Any?>> {
        require(orderByMetric in ALLOWED_ORDER_COLUMNS || orderByMetric in ALLOWED_COLUMNS) { "Disallowed order column: $orderByMetric" }
        require(tiebreakerId in ALLOWED_TIEBREAKER_COLUMNS) { "Disallowed tiebreaker column: $tiebreakerId" }
        val sql = "$selectAndFrom ORDER BY $orderByMetric DESC, $tiebreakerId ASC"
        return topN(sql, n, *params)
    }

    /** Safe percentage: null if denominator < minSample. */
    protected fun safePercent(numerator: Long, denominator: Long, minSample: Long = 1): Double? =
        if (denominator < minSample) null else numerator.toDouble() / denominator * 100

    /** Safe average: null if count = 0. */
    protected fun safeAvg(sum: Long, count: Long): Double? =
        if (count == 0L) null else sum.toDouble() / count

    /**
     * Coerce a native-query timestamptz scalar to [Instant]. Hibernate/JDBC returns
     * `java.sql.Timestamp` or `java.time.OffsetDateTime` (driver-dependent), never a bare
     * `Instant` — a direct `as Instant` cast throws. Mirrors the coercion in
     * RegistrationPendingTokenCleanupService.
     */
    protected fun toInstantOrNull(value: Any?): Instant? = when (value) {
        null -> null
        is Instant -> value
        is java.sql.Timestamp -> value.toInstant()
        is OffsetDateTime -> value.toInstant()
        else -> throw IllegalStateException("Unexpected timestamp type: ${value::class.java}")
    }
}
