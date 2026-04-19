package com.qleex.payments.entity

import com.qleex.payments.enums.RefundStatus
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
@Table(name = "refunds")
class Refund(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id", nullable = false)
    val payment: Payment,

    @Column(name = "amount_kopecks", nullable = false)
    val amountKopecks: Long,

    @Column(name = "provider_refund_id")
    var providerRefundId: String?,

    @Column(name = "idempotency_key", nullable = false)
    val idempotencyKey: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: RefundStatus = RefundStatus.PENDING,

    @Column(name = "requested_amount_kopecks")
    val requestedAmountKopecks: Long? = null,

    @Column(name = "provider_operation_key")
    val providerOperationKey: String? = null,

    @Column(name = "provider_observed_status")
    var providerObservedStatus: String? = null,

    @Column(name = "attempt_no", nullable = false)
    val attemptNo: Int = 1,

    @Column(name = "resolved_at")
    var resolvedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
