package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.ClientTopMasterDto
import com.qleex.analytics.dto.PerClientAnalyticsDto
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.contact.PiiMasker
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * Per-client admin analytics. Period metrics (counts/timeline/top-masters by created_at,
 * spend by completed_at) respect the caller's range cap; lifetime metrics are a separate
 * unbounded query. Spend is booking-derived (offline-safe), mirroring the revenue model.
 */
@Component
class PerClientQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getPerClientAnalytics(userId: UUID, period: AnalyticsPeriod): PerClientAnalyticsDto {
        // phone/email live in user_auth_identities (provider_user_id), NOT on users.
        val profile = em.nativeQueryNullableRows(
            """
            SELECT u.name, u.role, u.status, u.created_at, u.last_login_at,
                   (SELECT provider_user_id FROM user_auth_identities
                    WHERE user_id = u.id AND provider = 'PHONE' ORDER BY account_context LIMIT 1) AS phone,
                   (SELECT provider_user_id FROM user_auth_identities
                    WHERE user_id = u.id AND provider = 'EMAIL' ORDER BY account_context LIMIT 1) AS email
            FROM users u WHERE u.id = ?1
            """.trimIndent(),
            userId,
        ).firstOrNull() ?: throw NotFoundException("User $userId not found")

        val name = profile[0] as? String
        val role = profile[1] as String
        val status = profile[2] as String
        val memberSince = requireNotNull(toInstantOrNull(profile[3])) { "users.created_at is NOT NULL" }
        val lastLoginAt = toInstantOrNull(profile[4])
        val phone = (profile[5] as? String)?.let { PiiMasker.maskPhone(it) }
        val email = (profile[6] as? String)?.let { PiiMasker.maskEmail(it) }

        // --- Lifetime (unbounded) ---
        val lifetimeBookings = queryLong("SELECT COUNT(*) FROM bookings WHERE client_id = ?1", userId)
        val lifetimeCompleted = queryLong(
            "SELECT COUNT(*) FROM bookings WHERE client_id = ?1 AND status = 'COMPLETED'", userId,
        )
        val lifetimeSpentKopecks = queryLong(
            """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
               WHERE client_id = ?1 AND status = 'COMPLETED'""".trimIndent(),
            userId,
        )
        val uniqueMasters = queryLong("SELECT COUNT(DISTINCT master_id) FROM bookings WHERE client_id = ?1", userId)
        val lastBookingAt = toInstantOrNull(
            em.nativeQueryNullableRows(
                "SELECT MAX(created_at) FROM bookings WHERE client_id = ?1", userId,
            ).firstOrNull()?.get(0),
        )

        // --- Period-scoped (counts/timeline by created_at) ---
        val total = clientCount(userId, period, "")
        val prevTotal = clientCountComparison(userId, period)
        val completed = clientCount(userId, period, "status = 'COMPLETED'")
        val cancelledByClient = clientCount(userId, period, "status = 'CANCELLED' AND cancelled_by = 'CLIENT'")
        val cancelledByMaster = clientCount(userId, period, "status = 'CANCELLED' AND cancelled_by = 'MASTER'")
        // cancelled_by also allows 'SYSTEM' (auto-cancellations) — counted separately so the
        // three cancellation buckets reconcile to total cancelled.
        val cancelledBySystem = clientCount(userId, period, "status = 'CANCELLED' AND cancelled_by = 'SYSTEM'")
        val noShow = clientCount(userId, period, "status = 'NO_SHOW'")

        // Spend realized in the period (booking-derived, by completed_at).
        val spentInPeriodKopecks = queryLong(
            """SELECT COALESCE(SUM(service_price_snapshot_kopecks), 0) FROM bookings
               WHERE client_id = ?1 AND status = 'COMPLETED' AND completed_at >= ?2 AND completed_at < ?3""".trimIndent(),
            userId, period.fromInstant, period.toInstant,
        )

        val timelineRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at AT TIME ZONE 'UTC') AS d, COUNT(*) AS c
            FROM bookings WHERE client_id = ?1 AND created_at >= ?2 AND created_at < ?3
            GROUP BY DATE(created_at AT TIME ZONE 'UTC') ORDER BY d
            """.trimIndent(),
            userId, period.fromInstant, period.toInstant,
        )
        val timeline = zeroFilledTimeline(
            timelineRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        val topMasters = topNStable(
            """
            SELECT mp.id, mp.display_name, COUNT(*) AS cnt
            FROM bookings b JOIN master_profiles mp ON mp.id = b.master_id
            WHERE b.client_id = ?1 AND b.status = 'COMPLETED'
              AND b.completed_at >= ?2 AND b.completed_at < ?3
            GROUP BY mp.id, mp.display_name
            """.trimIndent(),
            orderByMetric = "cnt",
            tiebreakerId = "mp.id",
            params = arrayOf(userId, period.fromInstant, period.toInstant),
        ).map {
            ClientTopMasterDto(
                masterId = it[0] as UUID,
                displayName = it[1] as String,
                completedBookings = (it[2] as Number).toLong(),
            )
        }

        return PerClientAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            userId = userId,
            name = name,
            phoneMasked = phone,
            emailMasked = email,
            role = role,
            status = status,
            memberSince = memberSince,
            lastLoginAt = lastLoginAt,
            lastBookingAt = lastBookingAt,
            lifetimeBookings = lifetimeBookings,
            lifetimeCompleted = lifetimeCompleted,
            lifetimeSpentKopecks = lifetimeSpentKopecks,
            uniqueMasters = uniqueMasters,
            totalBookings = total,
            completedBookings = completed,
            cancelledByClient = cancelledByClient,
            cancelledByMaster = cancelledByMaster,
            cancelledBySystem = cancelledBySystem,
            noShowBookings = noShow,
            spentInPeriodKopecks = spentInPeriodKopecks,
            deltaBookings = deltaPercent(total, prevTotal),
            bookingTimeline = timeline,
            topMasters = topMasters,
        )
    }

    private fun clientCount(userId: UUID, period: AnalyticsPeriod, extra: String): Long {
        requireSafeExtraWhere(extra)
        val tail = if (extra.isBlank()) "" else " AND $extra"
        return queryLong(
            "SELECT COUNT(*) FROM bookings WHERE client_id = ?1 AND created_at >= ?2 AND created_at < ?3$tail",
            userId, period.fromInstant, period.toInstant,
        )
    }

    private fun clientCountComparison(userId: UUID, period: AnalyticsPeriod): Long = queryLong(
        "SELECT COUNT(*) FROM bookings WHERE client_id = ?1 AND created_at >= ?2 AND created_at < ?3",
        userId, period.comparisonFromInstant, period.fromInstant,
    )
}
