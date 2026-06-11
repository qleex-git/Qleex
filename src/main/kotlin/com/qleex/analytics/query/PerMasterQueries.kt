package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.BookingOutcomeAggregator
import com.qleex.analytics.deltaPercent
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.PerMasterAnalyticsDto
import com.qleex.analytics.dto.TimelinePoint
import com.qleex.analytics.nativeQueryNullableRows
import com.qleex.analytics.nativeQueryRows
import com.qleex.notifications.contact.PiiMasker
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

@Component
class PerMasterQueries(
    em: EntityManager,
    private val moneyAggregation: MoneyAggregation,
    private val bookingRevenue: BookingRevenueQueries,
    private val payoutAnalytics: PayoutAnalyticsQueries,
    private val outcomeAggregator: BookingOutcomeAggregator,
) : AnalyticsQuerySupport(em) {

    @Transactional(readOnly = true)
    fun getPerMasterAnalytics(masterId: UUID, period: AnalyticsPeriod): PerMasterAnalyticsDto {
        // phone/email live in user_auth_identities (provider_user_id), NOT on users.
        val profile = em.nativeQueryNullableRows(
            """
            SELECT mp.display_name, mp.city, mp.is_active,
                   (SELECT provider_user_id FROM user_auth_identities
                    WHERE user_id = u.id AND provider = 'PHONE' ORDER BY account_context LIMIT 1) AS phone,
                   (SELECT provider_user_id FROM user_auth_identities
                    WHERE user_id = u.id AND provider = 'EMAIL' ORDER BY account_context LIMIT 1) AS email
            FROM master_profiles mp JOIN users u ON mp.user_id = u.id
            WHERE mp.id = ?1
            """.trimIndent(),
            masterId,
        ).firstOrNull() ?: throw com.qleex.common.exception.NotFoundException("Master $masterId not found")

        val displayName = profile[0] as String
        val city = profile[1] as? String
        val isActive = profile[2] as Boolean
        val phone = (profile[3] as? String)?.let { PiiMasker.maskPhone(it) }
        val email = (profile[4] as? String)?.let { PiiMasker.maskEmail(it) }

        val outcome = outcomeAggregator.aggregate(period, masterId)
        val prevOutcome = outcomeAggregator.aggregate(
            AnalyticsPeriod(period.comparisonFrom, period.from.minusDays(1)),
            masterId,
        )

        val avgResponseMinutes = queryDoubleOrNull(
            """
            SELECT AVG(EXTRACT(EPOCH FROM (updated_at - created_at)) / 60)
            FROM bookings
            WHERE master_id = ?1 AND status IN ('CONFIRMED', 'COMPLETED', 'NO_SHOW')
              AND created_at >= ?2 AND created_at < ?3
            """.trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        )

        val uniqueClients = queryLong(
            "SELECT COUNT(DISTINCT client_id) FROM bookings WHERE master_id = ?1 AND created_at >= ?2 AND created_at < ?3",
            masterId, period.fromInstant, period.toInstant,
        )

        // payments has no master_id — must aggregate via JOIN bookings (see MoneyAggregation).
        val gmvKopecks = moneyAggregation.gmvKopecksForMaster(masterId, period)
        val masterRevenueGrossKopecks = bookingRevenue.grossKopecksForMaster(masterId, period)
        val bookedPipelineKopecks = bookingRevenue.bookedPipelineKopecksForMaster(masterId)
        val masterPaidOutKopecks = payoutAnalytics.paidOutKopecksForMaster(masterId, period)
        val masterPendingPayoutKopecks = payoutAnalytics.pendingPayoutKopecksForMaster(masterId)

        val timelineRaw = em.nativeQueryRows(
            """
            SELECT DATE(created_at) AS d, COUNT(*) AS c
            FROM bookings WHERE master_id = ?1 AND created_at >= ?2 AND created_at < ?3
            GROUP BY DATE(created_at) ORDER BY d
            """.trimIndent(),
            masterId, period.fromInstant, period.toInstant,
        )

        val timeline = zeroFilledTimeline(
            timelineRaw.map { (it[0] as LocalDate) to (it[1] as Number).toLong() },
            period,
        ).map { TimelinePoint(date = it.first, value = it.second) }

        val avgRating = queryDoubleOrNull(
            "SELECT AVG(rating) FROM reviews WHERE master_id = ?1",
            masterId,
        )

        val reviewCount = queryLong(
            "SELECT COUNT(*) FROM reviews WHERE master_id = ?1",
            masterId,
        )

        return PerMasterAnalyticsDto(
            meta = AnalyticsResponseMeta.from(period),
            masterId = masterId,
            displayName = displayName,
            city = city,
            isActive = isActive,
            phoneMasked = phone,
            emailMasked = email,
            totalBookings = outcome.total,
            pendingBookings = outcome.pending,
            confirmedBookings = outcome.confirmed,
            completedBookings = outcome.completed,
            cancelledByClient = outcome.cancelledByClient,
            cancelledByMaster = outcome.cancelledByMaster,
            noShowBookings = outcome.noShow,
            completionRate = outcome.completionRate,
            avgResponseMinutes = avgResponseMinutes,
            uniqueClients = uniqueClients,
            gmvKopecks = gmvKopecks,
            masterRevenueGrossKopecks = masterRevenueGrossKopecks,
            bookedPipelineKopecks = bookedPipelineKopecks,
            masterPaidOutKopecks = masterPaidOutKopecks,
            masterPendingPayoutKopecks = masterPendingPayoutKopecks,
            bookingTimeline = timeline,
            deltaBookings = deltaPercent(outcome.total, prevOutcome.total),
            avgRating = avgRating,
            reviewCount = reviewCount,
        )
    }
}
