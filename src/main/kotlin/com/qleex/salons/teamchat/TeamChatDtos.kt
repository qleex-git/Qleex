package com.qleex.salons.teamchat

import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class SendTeamMessageDto(
    @field:Size(max = 2000) val message: String,
    val bookingRefId: UUID? = null,
    val quickAction: String? = null,
)

data class TeamChatMessageDto(
    val id: UUID,
    val senderName: String,
    val senderRole: String,
    val message: String,
    val bookingRefId: UUID?,
    val bookingRefLabel: String?,
    val isQuickAction: Boolean,
    val isMine: Boolean,
    val createdAt: Instant,
)
