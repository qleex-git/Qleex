package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.RetentionCohort
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.dto.UserAnalyticsDto
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import com.qleex.analytics.repository.AnalyticsEventRepository
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalDate

@Component
class UserQueries(
    em: EntityManager,
    private val analyticsEventRepository: AnalyticsEventRepository,
) : AnalyticsQuerySupport(em) {

    fun getUserAnalytics(period: AnalyticsPeriod): UserAnalyticsDto {
        val now = Instant.now()
        val dau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(86400), now)
        val wau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(604800), now)
        val mau = analyticsEventRepository.countDistinctActiveUsers(now.minusSeconds(2592000), now)

        val newUsersRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d, COUNT(*) AS c
            FROM users
            WHERE created_at >= ?1 AND created_at < ?2 AND contact_kind <> 'STUB'
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val newUsersTimeline = zeroFilledTimeline(
            newUsersRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        val activeRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d, COUNT(DISTINCT user_id) AS c
            FROM analytics_events
            WHERE user_id IS NOT NULL AND created_at >= ?1 AND created_at < ?2
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val activeUsersTimeline = zeroFilledTimeline(
            activeRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        val providerRaw = em.nativeQueryRows(
            "SELECT provider, COUNT(DISTINCT user_id) FROM user_auth_identities GROUP BY provider",
        )
        val usersByProvider = providerRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        val roleRaw = em.nativeQueryRows("SELECT role, COUNT(*) FROM users WHERE contact_kind <> 'STUB' GROUP BY role")
        val usersByRole = roleRaw.associate { it[0] as String to (it[1] as Number).toLong() }

        val retentionCohorts = getRetentionCohorts(period)

        return UserAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            dau = dau, wau = wau, mau = mau,
            newUsersTimeline = newUsersTimeline,
            activeUsersTimeline = activeUsersTimeline,
            usersByProvider = usersByProvider,
            usersByRole = usersByRole,
            retentionCohorts = retentionCohorts,
        )
    }

    private fun getRetentionCohorts(period: AnalyticsPeriod): List<RetentionCohort> {
        val raw = em.nativeQueryNullableRows(
            """
            WITH cohorts AS (
                SELECT id AS user_id, DATE_TRUNC('week', created_at)::date AS cohort_week
                FROM users
                WHERE created_at >= ?1 AND created_at < ?2 AND contact_kind <> 'STUB'
            ),
            activity AS (
                SELECT DISTINCT user_id, DATE_TRUNC('week', created_at)::date AS activity_week
                FROM analytics_events
                WHERE user_id IS NOT NULL AND created_at >= ?1
            )
            SELECT c.cohort_week, COUNT(DISTINCT c.user_id) AS cohort_size,
                   a.activity_week,
                   COUNT(DISTINCT a.user_id) AS active_count
            FROM cohorts c
            LEFT JOIN activity a ON c.user_id = a.user_id
            GROUP BY c.cohort_week, a.activity_week
            ORDER BY c.cohort_week, a.activity_week
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val grouped = raw.groupBy { (it[0] as LocalDate) }

        return grouped.map { (cohortWeek, rows) ->
            val cohortSize = (rows.first()[1] as Number).toLong()
            val retentionByWeek = rows
                .filter { it[2] != null }
                .map { row ->
                    val activeCount = (row[3] as Number).toLong()
                    if (cohortSize > 0) activeCount.toDouble() / cohortSize * 100 else 0.0
                }
            RetentionCohort(
                cohortWeek = cohortWeek,
                cohortSize = cohortSize,
                retentionByWeek = retentionByWeek,
            )
        }
    }
}
