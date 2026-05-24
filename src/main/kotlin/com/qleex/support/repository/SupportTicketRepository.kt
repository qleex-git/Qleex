package com.qleex.support.repository

import com.qleex.support.entity.SupportTicket
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SupportTicketRepository : JpaRepository<SupportTicket, UUID> {

    fun findAllByAuthorIdOrderByUpdatedAtDesc(authorId: UUID, pageable: Pageable): Page<SupportTicket>

    fun findAllByAuthorIdAndStatusInOrderByUpdatedAtDesc(
        authorId: UUID, statuses: Collection<TicketStatus>, pageable: Pageable,
    ): Page<SupportTicket>

    @Query(
        """
        SELECT t FROM SupportTicket t
        WHERE (:status IS NULL OR t.status = :status)
          AND (:type IS NULL OR t.type = :type)
          AND (:authorId IS NULL OR t.author.id = :authorId)
          AND (:bookingId IS NULL OR t.booking.id = :bookingId)
        ORDER BY
          CASE t.status
            WHEN com.qleex.support.enums.TicketStatus.OPEN THEN 0
            WHEN com.qleex.support.enums.TicketStatus.IN_PROGRESS THEN 1
            WHEN com.qleex.support.enums.TicketStatus.RESOLVED THEN 2
            WHEN com.qleex.support.enums.TicketStatus.CLOSED THEN 3
          END,
          t.updatedAt DESC
        """
    )
    fun findAllFiltered(
        @Param("status") status: TicketStatus?,
        @Param("type") type: TicketType?,
        @Param("authorId") authorId: UUID?,
        @Param("bookingId") bookingId: UUID?,
        pageable: Pageable,
    ): Page<SupportTicket>

    fun countByAuthorIdAndCreatedAtAfter(authorId: UUID, after: Instant): Long

    // ─── Digest queries (TicketDigestScheduler) ─────────────────────────
    //
    // Plain SQL `count` on indexed `status` + `severity` columns. At MVP
    // ticket volume these are sub-ms; at scale (>10M tickets) consider
    // pre-aggregated `support_ticket_digest_stats` table or pg_stat sampling.

    /** Count tickets that need attention (open or in-progress). */
    fun countByStatusIn(statuses: Collection<TicketStatus>): Long

    /** Count tickets that are open/in-progress AND elevated severity. */
    fun countByStatusInAndSeverityIn(
        statuses: Collection<TicketStatus>,
        severities: Collection<TicketSeverity>,
    ): Long

    /**
     * Count actively open tickets older than [olderThan] — SLA risk proxy.
     * The team's first-response SLA is ~24h; tickets in OPEN status past
     * that age are the risk pool (IN_PROGRESS = a staffer has touched it,
     * so by definition the SLA timer was reset).
     */
    fun countByStatusAndCreatedAtBefore(status: TicketStatus, olderThan: Instant): Long

    /**
     * Count OPEN tickets with no assignee. After `assignTicket` runs the
     * status auto-flips to IN_PROGRESS, so this is exactly the "needs to be
     * picked up" queue depth.
     */
    @Query("SELECT COUNT(t) FROM SupportTicket t WHERE t.status = :status AND t.assignedTo IS NULL")
    fun countByStatusAndAssignedToIsNull(@Param("status") status: TicketStatus): Long
}
