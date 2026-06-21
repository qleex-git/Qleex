package com.qleex.chat.dto

import java.time.Instant
import java.util.UUID

/**
 * One conversation row in the unified chat inbox. A row is EITHER a booking thread (bookingId +
 * serviceName/status/startsAt set) OR a relationship/pair-chat thread (those four null) — booking
 * conversations are still never merged by peer. The FE renders the service/status line only when present.
 */
data class ChatInboxRowDto(
    val threadId: UUID,
    val bookingId: UUID?,
    val peerId: UUID,
    val peerName: String?,
    val peerAvatarUrl: String?,
    val serviceName: String?,
    val bookingStatus: String?,
    val startsAt: Instant?,
    val lastMessagePreview: String?,
    val lastMessageAt: Instant?,
    val lastMessageIsMine: Boolean,
    val unreadCount: Int,
    val chatWritable: Boolean,
    val muted: Boolean = false,
    val pinned: Boolean = false,
    val blocked: Boolean = false,
)

data class ChatInboxPageDto(
    val rows: List<ChatInboxRowDto>,
    val hasMore: Boolean,
)

data class ChatUnreadTotalDto(
    val count: Int,
)
