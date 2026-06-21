package com.qleex.support.entity

import com.qleex.bookings.entity.Booking
import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketSource
import com.qleex.support.enums.TicketStatus
import com.qleex.support.enums.TicketType
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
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
@Table(name = "support_tickets")
class SupportTicket(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "author_id", nullable = false)
    val author: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id")
    val booking: Booking? = null,

    // Relationship (pair-chat) thread a complaint targets when there is no booking. Lets chat
    // retention protect a reported bookingless message until the ticket closes (V39).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "thread_id")
    val thread: com.qleex.chat.entity.BookingChatThread? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val type: TicketType,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: TicketStatus = TicketStatus.OPEN,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val category: TicketCategory = TicketCategory.OTHER,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val severity: TicketSeverity = TicketSeverity.STANDARD,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val source: TicketSource = TicketSource.DIRECT,

    val subject: String? = null,

    @Column(name = "reply_count", nullable = false)
    var replyCount: Int = 0,

    @Column(name = "last_reply_at")
    var lastReplyAt: Instant? = null,

    @Column(name = "last_reply_preview")
    var lastReplyPreview: String? = null,

    @Column(name = "last_reply_by_role")
    @Enumerated(EnumType.STRING)
    var lastReplyByRole: Role? = null,

    @Column(name = "has_unread_staff_reply", nullable = false)
    var hasUnreadStaffReply: Boolean = false,

    @Column(name = "first_reply_at")
    var firstReplyAt: Instant? = null,

    @Column(name = "resolved_at")
    var resolvedAt: Instant? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_to")
    var assignedTo: User? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
