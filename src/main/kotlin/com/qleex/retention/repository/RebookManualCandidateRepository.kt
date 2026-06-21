package com.qleex.retention.repository

import com.qleex.bookings.entity.Booking
import com.qleex.retention.dto.RebookCandidateProjection
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

/**
 * Master-scoped variant of BookingRepository.findRebookCandidatesKeyset for the master-triggered
 * manual win-back send (Батч 3). Same eligibility pre-filter as the cron (COMPLETED, active user +
 * master, overdue past the pre-filter window, NO future booking, NOT opted out of REBOOK_REMINDERS,
 * NOT within the reminder cooldown) — just scoped to one master and LIMIT-bounded instead of keyset.
 * Lives in its own repository so the concurrently-edited BookingRepository isn't touched.
 */
interface RebookManualCandidateRepository : Repository<Booking, UUID> {

    @Query(
        value = """
            SELECT DISTINCT ON (b.client_id)
                b.client_id AS clientId, u.name AS clientName,
                u.telegram_client_chat_id AS clientChatId,
                b.master_id AS masterId, mp.id AS masterProfileId,
                mp.display_name AS masterDisplayName,
                mp.slug AS masterSlug, mp.timezone AS masterTimezone,
                b.service_id AS lastServiceId,
                ms.name AS lastServiceName,
                ms.is_active AS lastServiceActive,
                b.starts_at AS lastVisitAt
            FROM bookings b
            JOIN users u ON u.id = b.client_id
            JOIN master_profiles mp ON mp.id = b.master_id
            JOIN master_services ms ON ms.id = b.service_id
            WHERE b.master_id = :masterId
              AND b.status = 'COMPLETED'
              AND u.status = 'ACTIVE'
              AND mp.is_active = true
              AND b.starts_at < :overdueCutoff
              AND NOT EXISTS (SELECT 1 FROM bookings fb
                  WHERE fb.client_id = b.client_id AND fb.master_id = b.master_id
                  AND fb.status IN ('PENDING', 'CONFIRMED'))
              AND NOT EXISTS (SELECT 1 FROM notification_category_opt_outs nco
                  WHERE nco.user_id = b.client_id AND nco.category = 'REBOOK_REMINDERS')
              AND NOT EXISTS (SELECT 1 FROM retention_reminders rr
                  WHERE rr.client_id = b.client_id AND rr.master_id = b.master_id
                  AND rr.created_at > :cooldownCutoff)
            ORDER BY b.client_id, b.starts_at DESC
            LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun findCandidatesForMaster(
        @Param("masterId") masterId: UUID,
        @Param("overdueCutoff") overdueCutoff: Instant,
        @Param("cooldownCutoff") cooldownCutoff: Instant,
        @Param("limit") limit: Int,
    ): List<RebookCandidateProjection>

    @Query(
        value = """
            SELECT COUNT(*) FROM (
                SELECT DISTINCT b.client_id
                FROM bookings b
                JOIN users u ON u.id = b.client_id
                JOIN master_profiles mp ON mp.id = b.master_id
                WHERE b.master_id = :masterId
                  AND b.status = 'COMPLETED'
                  AND u.status = 'ACTIVE'
                  AND mp.is_active = true
                  AND b.starts_at < :overdueCutoff
                  AND NOT EXISTS (SELECT 1 FROM bookings fb
                      WHERE fb.client_id = b.client_id AND fb.master_id = b.master_id
                      AND fb.status IN ('PENDING', 'CONFIRMED'))
                  AND NOT EXISTS (SELECT 1 FROM notification_category_opt_outs nco
                      WHERE nco.user_id = b.client_id AND nco.category = 'REBOOK_REMINDERS')
                  AND NOT EXISTS (SELECT 1 FROM retention_reminders rr
                      WHERE rr.client_id = b.client_id AND rr.master_id = b.master_id
                      AND rr.created_at > :cooldownCutoff)
            ) sub
        """,
        nativeQuery = true,
    )
    fun countCandidatesForMaster(
        @Param("masterId") masterId: UUID,
        @Param("overdueCutoff") overdueCutoff: Instant,
        @Param("cooldownCutoff") cooldownCutoff: Instant,
    ): Long
}
