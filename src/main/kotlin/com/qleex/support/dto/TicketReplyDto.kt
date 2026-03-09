package com.qleex.support.dto

import com.qleex.support.entity.TicketReply
import com.qleex.users.enums.Role
import java.time.Instant
import java.util.UUID

data class TicketReplyDto(
    val id: UUID,
    val authorId: UUID,
    val authorName: String?,
    val authorRole: Role,
    val message: String,
    val isInternal: Boolean,
    val createdAt: Instant,
) {
    companion object {
        fun from(reply: TicketReply) = TicketReplyDto(
            id = reply.id!!,
            authorId = reply.author.id!!,
            authorName = reply.author.name,
            authorRole = reply.author.role,
            message = reply.message,
            isInternal = reply.isInternal,
            createdAt = reply.createdAt,
        )
    }
}
