package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.CohortRetentionDto
import com.qleex.analytics.dto.CohortRow
import com.qleex.analytics.nativeQueryRows
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Client retention cohorts by signup month — derived entirely from users.created_at + bookings,
 * so no new column / collection is needed. Window = the last [MONTHS] signup-month cohorts.
 */
@Component
class CohortQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getRetention(period: AnalyticsPeriod): CohortRetentionDto {
        val firstCohortMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).minusMonths((MONTHS - 1).toLong())
        val since = firstCohortMonth.atStartOfDay().toInstant(ZoneOffset.UTC)

        // Cohort sizes: clients who signed up in each month of the window.
        val sizes = em.nativeQueryRows(
            """
            SELECT TO_CHAR(DATE_TRUNC('month', created_at AT TIME ZONE 'UTC'), 'YYYY-MM') AS m, COUNT(*)
            FROM users WHERE role = 'CLIENT' AND created_at >= ?1
            GROUP BY 1 ORDER BY 1
            """.trimIndent(),
            since,
        ).associate { (it[0] as String) to (it[1] as Number).toLong() }

        // Active clients per (cohort month, month offset since signup).
        val active = em.nativeQueryRows(
            """
            SELECT TO_CHAR(DATE_TRUNC('month', u.created_at AT TIME ZONE 'UTC'), 'YYYY-MM') AS cohort,
                   (EXTRACT(YEAR FROM b.created_at AT TIME ZONE 'UTC') * 12 + EXTRACT(MONTH FROM b.created_at AT TIME ZONE 'UTC'))
                 - (EXTRACT(YEAR FROM u.created_at AT TIME ZONE 'UTC') * 12 + EXTRACT(MONTH FROM u.created_at AT TIME ZONE 'UTC')) AS offset,
                   COUNT(DISTINCT u.id) AS active
            FROM users u JOIN bookings b ON b.client_id = u.id
            WHERE u.role = 'CLIENT' AND u.created_at >= ?1
            GROUP BY 1, 2
            """.trimIndent(),
            since,
        )
        // cohort -> (offset -> active count)
        val activeMap = HashMap<String, HashMap<Int, Long>>()
        for (row in active) {
            val cohort = row[0] as String
            val offset = (row[1] as Number).toInt()
            if (offset < 0) continue
            activeMap.getOrPut(cohort) { HashMap() }[offset] = (row[2] as Number).toLong()
        }

        val now = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1)
        val cohorts = sizes.entries.map { (month, size) ->
            val cohortStart = LocalDate.parse("$month-01")
            val monthsElapsed = ((now.year - cohortStart.year) * 12 + (now.monthValue - cohortStart.monthValue))
                .coerceIn(0, MONTHS - 1)
            val byOffset = activeMap[month] ?: emptyMap()
            val retention = (0..monthsElapsed).map { off ->
                if (size == 0L) null else (byOffset[off] ?: 0L).toDouble() / size * 100
            }
            CohortRow(cohortMonth = month, size = size, retention = retention)
        }

        return CohortRetentionDto(
            meta = AnalyticsResponseMeta.from(period),
            maxOffset = MONTHS - 1,
            cohorts = cohorts,
        )
    }

    companion object {
        private const val MONTHS = 6
    }
}
