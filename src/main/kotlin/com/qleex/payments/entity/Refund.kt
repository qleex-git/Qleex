package com.qleex.payments.entity

import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "refunds")
class Refund(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id", nullable = false)
    val payment: Payment,

    @Column(name = "amount_kopecks", nullable = false)
    val amountKopecks: Int,

    @Column(name = "provider_refund_id")
    var providerRefundId: String?,

    @Column(name = "idempotency_key", nullable = false)
    val idempotencyKey: UUID,

    @Column(nullable = false)
    var status: String = "PENDING",

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
