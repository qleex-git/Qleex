package com.qleex.giftcards.entity

import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.payments.entity.Payment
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
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "gift_cards")
class GiftCard(
    @Column(nullable = false, unique = true) val code: String,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "purchaser_id", nullable = false) val purchaser: User,

    @Column(name = "amount_kopecks", nullable = false) val amountKopecks: Long,
    @Column(name = "balance_kopecks", nullable = false) var balanceKopecks: Long,

    @Enumerated(EnumType.STRING) @Column(nullable = false)
    var status: GiftCardStatus = GiftCardStatus.PENDING,

    @Column(name = "recipient_email") val recipientEmail: String? = null,
    @Column(name = "recipient_phone") val recipientPhone: String? = null,
    @Column(name = "recipient_name") val recipientName: String? = null,
    @Column val message: String? = null,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "master_id")
    val master: MasterProfile? = null,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "payment_id")
    var payment: Payment? = null,

    @Column(name = "purchased_at") var purchasedAt: Instant? = null,
    @Column(name = "activated_at") var activatedAt: Instant? = null,
    @Column(name = "expires_at", nullable = false) var expiresAt: Instant,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "redeemed_by")
    var redeemedBy: User? = null,
    @Column(name = "redeemed_at") var redeemedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false) val createdAt: Instant = Instant.now(),

    @Id @GeneratedValue(strategy = GenerationType.UUID) val id: UUID? = null,
)
