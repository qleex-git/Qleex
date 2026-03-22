package com.qleex.giftcards.entity

import com.qleex.bookings.entity.Booking
import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "gift_card_usages")
class GiftCardUsage(
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "gift_card_id", nullable = false)
    val giftCard: GiftCard,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "booking_id", nullable = false)
    val booking: Booking,

    @Column(name = "amount_kopecks", nullable = false) val amountKopecks: Int,

    @Column(name = "created_at", nullable = false, updatable = false) val createdAt: Instant = Instant.now(),

    @Id @GeneratedValue(strategy = GenerationType.UUID) val id: UUID? = null,
)
