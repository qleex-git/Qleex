package com.qleex.retention.repository

import com.qleex.retention.entity.RetentionReminder
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RetentionReminderRepository : JpaRepository<RetentionReminder, UUID> {

    /**
     * The most-recent DISPATCHED, not-yet-converted reminder for this (client, master) whose
     * dispatch is still within the attribution window — the reminder a new booking is credited to.
     * Pass PageRequest.of(0, 1); cooldown means there's normally ≤1 such row.
     */
    @Query("""
        SELECT r FROM RetentionReminder r
        WHERE r.client.id = :clientId AND r.master.id = :masterId
          AND r.status = com.qleex.retention.enums.ReminderStatus.DISPATCHED
          AND r.convertedBookingId IS NULL
          AND r.dispatchedAt >= :windowStart
        ORDER BY r.dispatchedAt DESC
    """)
    fun findAttributable(
        @Param("clientId") clientId: UUID,
        @Param("masterId") masterId: UUID,
        @Param("windowStart") windowStart: Instant,
        pageable: Pageable,
    ): List<RetentionReminder>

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
