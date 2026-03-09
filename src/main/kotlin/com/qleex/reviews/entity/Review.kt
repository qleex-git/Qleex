package com.qleex.reviews.entity

import com.qleex.bookings.entity.Booking
import com.qleex.masters.entity.MasterProfile
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.users.entity.User
import jakarta.persistence.*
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
