package com.qleex.chat

import java.time.Instant
import java.util.UUID

data class ChatMessageEventData(
    val messageId: UUID,
    val threadId: UUID,
    val bookingId: UUID,
    val senderId: UUID,
    val senderName: String,
    val senderRole: String,
    val recipientId: UUID,
    val recipientTelegramChatId: Long?,
    val messagePreview: String,
    val serviceName: String,
    val createdAt: Instant,
)
