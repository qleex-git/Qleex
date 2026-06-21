package com.qleex.chat.dto

import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class SendChatMessageDto(
    // Optional now: a message may be a photo with no caption. Non-blank is enforced in the
    // service only when there is no attachment.
    @field:Size(max = 1000)
    val message: String = "",
    val clientMessageId: UUID? = null,
    // Photo attachment: a presigned-uploaded S3 object key (purpose=chat) + its metadata.
    val attachmentObjectKey: String? = null,
    val attachmentContentType: String? = null,
    val attachmentWidth: Int? = null,
    val attachmentHeight: Int? = null,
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
    /** C2: inline-action discriminator for SYSTEM auto-cards ("REVIEW_REQUEST"/"REBOOK"); null otherwise. */
    val systemAction: String? = null,
    // Echoed back so the client can reconcile its optimistic message with the persisted one
    // (and de-dup a WS echo of its own send). Null for messages it didn't originate.
    val clientMessageId: UUID? = null,
    val attachmentUrl: String? = null,
    val attachmentWidth: Int? = null,
    val attachmentHeight: Int? = null,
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
    // Null for a relationship (pair-chat) thread.
    val bookingId: UUID?,
    val chatAvailable: Boolean,
    val chatWritable: Boolean,
    val chatWritableUntil: Instant?,
    val chatClosed: Boolean,
    val unreadCount: Int,
    // Read-receipt signal: the other participant's last-read timestamp. A message of mine
    // with createdAt <= peerLastReadAt has been read (✓✓). Null until the peer reads anything.
    val peerLastReadAt: Instant? = null,
    /** Pair-level block active (either side) — input is disabled, a banner is shown. */
    val blocked: Boolean = false,
)

data class ChatMessagesResponseDto(
    val messages: List<ChatMessageDto>,
    val threadInfo: ChatThreadInfoDto,
)

data class UnreadCountDto(
    val count: Int,
)

/**
 * Result of opening (or continuing) a direct pair-chat from a client card. Carries the resolved
 * threadId so the frontend can switch from clientId-addressing (initiate) to threadId-addressing
 * (read/reply) for the rest of the conversation, plus the sent message itself.
 */
data class OpenDirectChatResultDto(
    val threadId: UUID,
    val message: ChatMessageDto,
)

data class MarkReadResultDto(
    val count: Int,
)
