package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.dto.AnalyticsResponseMeta
import com.qleex.analytics.dto.OnboardingFunnelDto
import com.qleex.analytics.dto.OnboardingStage
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Component

@Component
class OnboardingQueries(em: EntityManager) : AnalyticsQuerySupport(em) {

    fun getOnboardingFunnel(period: AnalyticsPeriod): OnboardingFunnelDto {
        val registered = queryLong(
            "SELECT COUNT(*) FROM master_profiles WHERE created_at >= ?1 AND created_at < ?2",
            period.fromInstant, period.toInstant,
        )

        val profileComplete = queryLong(
            """
            SELECT COUNT(*) FROM master_profiles
            WHERE created_at >= ?1 AND created_at < ?2
              AND display_name IS NOT NULL AND city IS NOT NULL AND bio IS NOT NULL
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val hasService = queryLong(
            """
            SELECT COUNT(DISTINCT mp.id) FROM master_profiles mp
            JOIN master_services ms ON ms.master_id = mp.id
            WHERE mp.created_at >= ?1 AND mp.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val hasSchedule = queryLong(
            """
            SELECT COUNT(DISTINCT mp.id) FROM master_profiles mp
            JOIN master_schedules msc ON msc.master_id = mp.id
            WHERE mp.created_at >= ?1 AND mp.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val receivedBooking = queryLong(
            """
            SELECT COUNT(DISTINCT mp.id) FROM master_profiles mp
            JOIN bookings b ON b.master_id = mp.id
            WHERE mp.created_at >= ?1 AND mp.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val completedFirst = queryLong(
            """
            SELECT COUNT(DISTINCT mp.id) FROM master_profiles mp
            JOIN bookings b ON b.master_id = mp.id AND b.status = 'COMPLETED'
            WHERE mp.created_at >= ?1 AND mp.created_at < ?2
            """.trimIndent(),
            period.fromInstant, period.toInstant,
        )

        val stages = listOf(
            OnboardingStage("registered", registered),
            OnboardingStage("profile_completed", profileComplete),
            OnboardingStage("first_service_added", hasService),
            OnboardingStage("schedule_set", hasSchedule),
            OnboardingStage("first_booking_received", receivedBooking),
            OnboardingStage("first_booking_completed", completedFirst),
        )

        return OnboardingFunnelDto(
            meta = AnalyticsResponseMeta.from(period),
            cohortSize = registered,
            stages = stages,
        )
    }
}
