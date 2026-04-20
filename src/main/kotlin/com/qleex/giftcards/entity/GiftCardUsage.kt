package com.qleex.giftcards.entity

import com.qleex.bookings.entity.Booking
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
@Table(name = "gift_card_usages")
class GiftCardUsage(
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "gift_card_id", nullable = false)
    val giftCard: GiftCard,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "booking_id", nullable = false)
    val booking: Booking,

    @Column(name = "amount_kopecks", nullable = false) val amountKopecks: Long,

    @Column(name = "created_at", nullable = false, updatable = false) val createdAt: Instant = Instant.now(),

    @Id @GeneratedValue(strategy = GenerationType.UUID) val id: UUID? = null,
)
