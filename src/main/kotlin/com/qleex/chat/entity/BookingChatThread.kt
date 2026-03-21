package com.qleex.chat.entity

import com.qleex.bookings.entity.Booking
import com.qleex.chat.enums.ChatThreadStatus
import jakarta.persistence.*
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

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
