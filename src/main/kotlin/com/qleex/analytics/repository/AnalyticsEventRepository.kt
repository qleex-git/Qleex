package com.qleex.analytics.repository

import com.qleex.analytics.entity.AnalyticsEvent
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface AnalyticsEventRepository : JpaRepository<AnalyticsEvent, UUID> {

    /**
     * F79: bulk-delete analytics_events older than [cutoff].
     * Used by [com.qleex.analytics.AnalyticsEventRetentionPolicy] — IP and
     * UserAgent fields are personal data under 152-ФЗ Roskomnadzor guidance,
     * so unbounded retention is non-compliant.
     */
    @Modifying
    @Transactional
    @Query("DELETE FROM AnalyticsEvent e WHERE e.createdAt < :cutoff")
    fun deleteOlderThan(@Param("cutoff") cutoff: Instant): Int

    @Query("""
        SELECT COUNT(DISTINCT e.userId) FROM AnalyticsEvent e
        WHERE e.createdAt >= :from AND e.createdAt < :to
    """)
    fun countDistinctActiveUsers(
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Long

    @Query("""
        SELECT COUNT(*) FROM AnalyticsEvent e
        WHERE e.eventName = :eventName
          AND e.createdAt >= :from AND e.createdAt < :to
    """)
    fun countByEventNameAndPeriod(
        @Param("eventName") eventName: String,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Long

    @Query("""
        SELECT COUNT(DISTINCT e.sessionId) FROM AnalyticsEvent e
        WHERE e.platform = :platform
          AND e.createdAt >= :from AND e.createdAt < :to
    """)
    fun countDistinctSessionsByPlatform(
        @Param("platform") platform: String,
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): Long
}
