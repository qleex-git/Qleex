package com.qleex.payments.entity

import com.qleex.bookings.entity.Booking
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import jakarta.persistence.*
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "payments")
class Payment(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false)
    val booking: Booking,

    @Column(name = "amount_kopecks", nullable = false)
    val amountKopecks: Int,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: PaymentStatus = PaymentStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var provider: PaymentProvider = PaymentProvider.STUB,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var role: PaymentRole = PaymentRole.DEPOSIT,

    @Column(name = "platform_fee_kopecks", nullable = false)
    var platformFeeKopecks: Int = 0,

    @Column(name = "master_payout_kopecks", nullable = false)
    var masterPayoutKopecks: Int = 0,

    /** Snapshot of master's platform fee % at the time this payment was created.
     *  Immune to later admin changes to master_profiles.platform_fee_percent. */
    @Column(name = "platform_fee_percent_snapshot", nullable = false)
    var platformFeePercentSnapshot: BigDecimal = BigDecimal.ZERO,

    @Column(name = "external_id")
    var externalId: String? = null,

    @Column(name = "confirmation_url")
    var confirmationUrl: String? = null,

    @Column(name = "idempotency_key")
    var idempotencyKey: UUID? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
