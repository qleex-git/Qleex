package com.qleex.chat.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class SendChatMessageDto(
    @field:NotBlank
    @field:Size(max = 1000)
    val message: String,
    val clientMessageId: UUID? = null,
)

data class ChatMessageDto(
    val id: UUID,
    val senderId: UUID,
    val senderName: String?,
    val senderRole: String,
    val isMe: Boolean,
    val message: String,
    val messageType: String,
    val visibility: String,
    val createdAt: Instant,
)

/** Read-only projection of a booking chat message for admin moderation / dispute review. */
data class AdminBookingChatMessageDto(
    val id: UUID,
    val senderId: UUID,
    val senderName: String?,
    val senderRole: String,
    val message: String,
    val messageType: String,
    val createdAt: Instant,
)

data class ChatThreadInfoDto(
    val threadId: UUID,
    val bookingId: UUID,
    val chatAvailable: Boolean,
    val chatWritable: Boolean,
    val chatWritableUntil: Instant?,
    val chatClosed: Boolean,
    val unreadCount: Int,
    // Read-receipt signal: the other participant's last-read timestamp. A message of mine
    // with createdAt <= peerLastReadAt has been read (✓✓). Null until the peer reads anything.
    val peerLastReadAt: Instant? = null,
)

data class ChatMessagesResponseDto(
    val messages: List<ChatMessageDto>,
    val threadInfo: ChatThreadInfoDto,
)

data class UnreadCountDto(
    val count: Int,
)

data class MarkReadResultDto(
    val count: Int,
)
