package com.qleex.support.repository

import com.qleex.support.entity.SupportTicket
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
}
