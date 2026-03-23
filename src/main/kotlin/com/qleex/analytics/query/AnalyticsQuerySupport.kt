package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.MetricDefinitions
import com.qleex.analytics.nativeQueryRows
import com.qleex.analytics.nativeQueryNullableRows
import jakarta.persistence.EntityManager
import java.time.Instant
import java.time.LocalDate

/**
 * Shared query primitives for all analytics domain query classes.
 * Eliminates duplicated period/delta/timeline logic across the codebase.
 */
open class AnalyticsQuerySupport(
    protected val em: EntityManager,
) {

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
        val where = "WHERE created_at >= ?1 AND created_at < ?2${if (extraWhere.isNotBlank()) " AND $extraWhere" else ""}"
        return queryLong("SELECT COUNT(*) FROM $table $where", period.fromInstant, period.toInstant)
    }

    protected fun countInComparison(table: String, period: AnalyticsPeriod, extraWhere: String = ""): Long {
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
        val sql = "$selectAndFrom ORDER BY $orderByMetric DESC, $tiebreakerId ASC"
        return topN(sql, n, *params)
    }

    /** Safe percentage: null if denominator < minSample. */
    protected fun safePercent(numerator: Long, denominator: Long, minSample: Long = 1): Double? =
        if (denominator < minSample) null else numerator.toDouble() / denominator * 100

    /** Safe average: null if count = 0. */
    protected fun safeAvg(sum: Long, count: Long): Double? =
        if (count == 0L) null else sum.toDouble() / count
}
