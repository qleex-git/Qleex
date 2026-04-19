package com.qleex.payments.entity

import com.qleex.bookings.entity.Booking
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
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
    val amountKopecks: Long,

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
    var platformFeeKopecks: Long = 0L,

    @Column(name = "master_payout_kopecks", nullable = false)
    var masterPayoutKopecks: Long = 0L,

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

    @Enumerated(EnumType.STRING)
    @Column(name = "capture_mode")
    var captureMode: CaptureMode? = null,

    @Column(name = "deposit_amount_kopecks")
    var depositAmountKopecks: Long? = null,

    @Column(name = "hold_expires_at")
    var holdExpiresAt: Instant? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "saved_payment_method_id")
    var savedPaymentMethod: SavedPaymentMethod? = null,

    @Column(name = "save_payment_method_requested", nullable = false)
    var savePaymentMethodRequested: Boolean = false,

    @Column(name = "capture_idempotency_key")
    var captureIdempotencyKey: UUID? = null,

    @Column(name = "cancel_idempotency_key")
    var cancelIdempotencyKey: UUID? = null,

    @Column(name = "captured_amount_kopecks")
    var capturedAmountKopecks: Long? = null,

    @Column(name = "provider_raw_status")
    var providerRawStatus: String? = null,

    @Column(name = "provider_last_error_code")
    var providerLastErrorCode: String? = null,

    @Column(name = "provider_payment_id")
    var providerPaymentId: String? = null,

    @Column(name = "device_id")
    var deviceId: String? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reconfirmation_intent_id")
    var reconfirmationIntent: PaymentReconfirmationIntent? = null,

    @Column(name = "captured_at")
    var capturedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
