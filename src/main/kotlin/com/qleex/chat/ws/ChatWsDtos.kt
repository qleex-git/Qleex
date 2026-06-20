package com.qleex.chat.ws

import java.time.Instant
import java.util.UUID

/** Pushed to the recipient when a new chat message lands — the client invalidates that thread. */
data class ChatMessageWsDto(
    val type: String = "chat-message",
    val bookingId: UUID,
    val threadId: UUID,
    val messageId: UUID,
    val senderId: UUID,
    val preview: String,
    val createdAt: Instant,
)

/** Pushed when the recipient's aggregate unread count changes — drives the nav badge. */
data class UnreadTotalWsDto(
    val type: String = "unread-total",
    val count: Int,
)

/** Ephemeral typing indicator relayed to the other participant (never persisted). */
data class TypingWsDto(
    val type: String = "typing",
    val bookingId: UUID,
    val userId: UUID,
    val typing: Boolean,
)

/** Pushed to the message author when the peer reads — flips their ✓ to ✓✓ live. */
data class ReadReceiptWsDto(
    val type: String = "read",
    val bookingId: UUID,
    val readerId: UUID,
    val lastReadAt: Instant,
)
