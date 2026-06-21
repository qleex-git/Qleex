package com.qleex.chat

import java.time.Instant
import java.util.UUID

data class ChatMessageEventData(
    val messageId: UUID,
    val threadId: UUID,
    // Null for a relationship (pair-chat) thread — the message isn't tied to a booking. Consumers
    // deep-link to the thread (not a booking) and skip the service line when these are null.
    val bookingId: UUID?,
    val senderId: UUID,
    val senderName: String,
    val senderRole: String,
    val recipientId: UUID,
    val recipientTelegramChatId: Long?,
    val messagePreview: String,
    val serviceName: String?,
    val createdAt: Instant,
)
