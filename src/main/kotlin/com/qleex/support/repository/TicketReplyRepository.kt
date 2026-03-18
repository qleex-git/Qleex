package com.qleex.support.repository

import com.qleex.support.entity.TicketReply
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface TicketReplyRepository : JpaRepository<TicketReply, UUID> {

    fun findAllByTicketIdOrderByCreatedAtAsc(ticketId: UUID): List<TicketReply>

    fun findAllByTicketIdAndIsInternalFalseOrderByCreatedAtAsc(ticketId: UUID): List<TicketReply>

    fun countByTicket_AuthorIdAndCreatedAtAfter(authorId: UUID, after: Instant): Long

    fun findAllByTicketIdInAndIsInternalFalseOrderByCreatedAtAsc(ticketIds: List<UUID>): List<TicketReply>
}
