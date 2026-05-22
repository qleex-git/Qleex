package com.qleex.salons.teamchat

import com.qleex.bookings.entity.Booking
import com.qleex.salons.entity.Salon
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "team_chat_threads")
class TeamChatThread(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_id", nullable = false)
    val salon: Salon,

    @Column(nullable = false)
    var status: String = "OPEN",

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

@Entity
@Table(name = "team_chat_messages")
class TeamChatMessage(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "thread_id", nullable = false)
    val thread: TeamChatThread,

    // V59 relaxed sender_id to nullable + ON DELETE SET NULL to support
    // 152-ФЗ erasure without blocking on the chat-history FK. Existing
    // sends still populate the column at insert time; only post-erasure
    // reads see null. The denormalized [senderName] + [senderRole] are
    // the audit trail when sender is null.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "sender_id")
    val sender: User?,

    @Column(name = "sender_name", nullable = false)
    val senderName: String,

    @Column(name = "sender_role", nullable = false)
    val senderRole: String,

    @Column(nullable = false)
    val message: String,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_ref_id")
    val bookingRef: Booking? = null,

    @Column(name = "is_quick_action", nullable = false)
    val isQuickAction: Boolean = false,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

@Entity
@Table(name = "team_chat_reads")
class TeamChatRead(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "thread_id", nullable = false)
    val thread: TeamChatThread,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "last_read_message_id")
    var lastReadMessage: TeamChatMessage? = null,

    @Column(name = "last_read_at", nullable = false)
    var lastReadAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
