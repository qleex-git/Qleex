package com.qleex.support.dto

import com.qleex.support.entity.SupportTicket
import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketSource
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import com.qleex.support.enums.WaitingFor
import com.qleex.users.enums.Role
import java.time.Instant
import java.util.UUID

data class SupportTicketDto(
    val id: UUID,
    val authorId: UUID,
    val authorName: String?,
    val authorRole: Role,
    val bookingId: UUID?,
    val type: TicketType,
    val status: TicketStatus,
    val category: TicketCategory,
    val severity: TicketSeverity,
    val source: TicketSource,
    val subject: String?,
    val replyCount: Int,
    val lastReplyAt: Instant?,
    val lastReplyPreview: String?,
    val lastReplyByRole: Role?,
    val waitingFor: WaitingFor,
    val hasUnreadStaffReply: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        fun from(ticket: SupportTicket) = SupportTicketDto(
            id = ticket.id!!,
            authorId = ticket.author.id!!,
            authorName = ticket.author.name,
            authorRole = ticket.author.role,
            bookingId = ticket.booking?.id,
            type = ticket.type,
            status = ticket.status,
            category = ticket.category,
            severity = ticket.severity,
            source = ticket.source,
            subject = ticket.subject,
            replyCount = ticket.replyCount,
            lastReplyAt = ticket.lastReplyAt,
            lastReplyPreview = ticket.lastReplyPreview,
            lastReplyByRole = ticket.lastReplyByRole,
            waitingFor = computeWaitingFor(ticket),
            hasUnreadStaffReply = ticket.hasUnreadStaffReply,
            createdAt = ticket.createdAt,
            updatedAt = ticket.updatedAt,
        )

        private fun computeWaitingFor(ticket: SupportTicket): WaitingFor = when {
            ticket.status == TicketStatus.RESOLVED || ticket.status == TicketStatus.CLOSED -> WaitingFor.NONE
            ticket.lastReplyByRole in listOf(Role.SUPPORT, Role.ADMIN) -> WaitingFor.USER
            else -> WaitingFor.SUPPORT
        }
    }
}
