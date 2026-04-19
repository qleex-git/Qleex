package com.qleex.payments.payout.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.payments.entity.Payment
import com.qleex.payments.payout.enums.PayoutFlowType
import com.qleex.payments.payout.enums.PayoutStatus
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
@Table(name = "payouts")
class Payout(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id", nullable = false)
    val payment: Payment,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_user_id", nullable = false)
    val masterUser: User,

    @Column(name = "gross_amount_kopecks", nullable = false)
    val grossAmountKopecks: Long,

    @Column(name = "platform_fee_kopecks", nullable = false)
    val platformFeeKopecks: Long,

    @Column(name = "net_amount_kopecks", nullable = false)
    val netAmountKopecks: Long,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: PayoutStatus = PayoutStatus.PENDING,

    @Column(name = "available_at", nullable = false)
    val availableAt: Instant,

    @Column(name = "scheduled_at")
    var scheduledAt: Instant? = null,

    @Column(name = "processed_at")
    var processedAt: Instant? = null,

    @Column(nullable = false)
    var provider: String = "STUB",

    @Column(name = "provider_payout_id")
    var providerPayoutId: String? = null,

    @Column(name = "provider_operation_key")
    var providerOperationKey: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "provider_flow_type", nullable = false)
    var providerFlowType: PayoutFlowType = PayoutFlowType.BANK_TRANSFER,

    @Column(name = "provider_batch_id")
    var providerBatchId: String? = null,

    @Column(name = "provider_correlation_id")
    var providerCorrelationId: String? = null,

    @Column(name = "attempt_no", nullable = false)
    var attemptNo: Int = 1,

    @Column(name = "error_message")
    var errorMessage: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
