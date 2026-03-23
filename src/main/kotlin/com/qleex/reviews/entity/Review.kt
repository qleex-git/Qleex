package com.qleex.reviews.entity

import com.qleex.bookings.entity.Booking
import com.qleex.masters.entity.MasterProfile
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.reviews.enums.ReviewModerationStatus
import com.qleex.users.entity.User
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
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "reviews")
class Review(
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false, unique = true)
    val booking: Booking,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    val rating: Int,

    @Column
    val text: String? = null,

    @Column(name = "master_reply")
    var masterReply: String? = null,

    @Column(name = "master_reply_at")
    var masterReplyAt: Instant? = null,

    @Column(name = "master_reply_edited_at")
    var masterReplyEditedAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "moderation_status", nullable = false)
    var moderationStatus: ReviewModerationStatus = ReviewModerationStatus.APPROVED,

    @Column(name = "moderation_reason")
    var moderationReason: String? = null,

    @Column(name = "moderated_by")
    var moderatedBy: UUID? = null,

    @Column(name = "moderated_at")
    var moderatedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

fun Review.toReplyEventData() = ReviewReplyEventData(
    reviewId = id!!,
    clientId = client.id!!,
    clientChatId = client.telegramClientChatId,
    masterDisplayName = master.displayName,
    serviceName = booking.service.name,
)
