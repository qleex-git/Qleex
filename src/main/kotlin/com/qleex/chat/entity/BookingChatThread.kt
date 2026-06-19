package com.qleex.chat.entity

import com.qleex.bookings.entity.Booking
import com.qleex.chat.enums.ChatThreadStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "booking_chat_threads")
class BookingChatThread(
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false, unique = true)
    val booking: Booking,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: ChatThreadStatus = ChatThreadStatus.OPEN,

    @Column(name = "opened_at", nullable = false)
    val openedAt: Instant = Instant.now(),

    @Column(name = "closed_at")
    var closedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    // Denormalized "last message" cache for the inbox list (V28). Maintained in the same
    // transaction as each message insert; reconciled nightly. Null until the first message.
    @Column(name = "last_message_at")
    var lastMessageAt: Instant? = null,

    @Column(name = "last_message_preview")
    var lastMessagePreview: String? = null,

    @Column(name = "last_message_sender_id")
    var lastMessageSenderId: UUID? = null,

    @Column(name = "last_message_visibility")
    var lastMessageVisibility: String? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
) {
    /** Refresh the denormalized last-message cache. Call within the insert transaction. */
    fun touchLastMessage(at: Instant, preview: String, senderId: UUID, visibility: String) {
        lastMessageAt = at
        lastMessagePreview = preview.take(100)
        lastMessageSenderId = senderId
        lastMessageVisibility = visibility
    }
}
