package com.qleex.retention.repository

import com.qleex.retention.entity.RetentionReminder
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RetentionReminderRepository : JpaRepository<RetentionReminder, UUID> {

    @Query("""
        SELECT COUNT(r) > 0 FROM RetentionReminder r
        WHERE r.client.id = :clientId AND r.master.id = :masterId
          AND r.createdAt > :cooldownCutoff
    """)
    fun existsRecentByClientAndMaster(
        @Param("clientId") clientId: UUID,
        @Param("masterId") masterId: UUID,
        @Param("cooldownCutoff") cooldownCutoff: Instant,
    ): Boolean

    @Query("""
        SELECT COUNT(r) FROM RetentionReminder r
        WHERE r.client.id = :clientId
          AND r.createdAt >= :dayStart AND r.createdAt < :dayEnd
    """)
    fun countByClientIdAndDay(
        @Param("clientId") clientId: UUID,
        @Param("dayStart") dayStart: Instant,
        @Param("dayEnd") dayEnd: Instant,
    ): Long
}
