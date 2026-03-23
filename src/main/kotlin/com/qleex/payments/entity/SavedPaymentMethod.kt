package com.qleex.payments.entity

import com.qleex.payments.enums.BindingSource
import com.qleex.payments.enums.ConsentSource
import com.qleex.payments.enums.PaymentMethodDeactivationReason
import com.qleex.payments.enums.PaymentMethodType
import com.qleex.payments.enums.PaymentProvider
import com.qleex.payments.enums.SavedPaymentMethodStatus
import com.qleex.payments.enums.UsageType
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
@Table(name = "saved_payment_methods")
class SavedPaymentMethod(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var provider: PaymentProvider = PaymentProvider.STUB,

    @Column(name = "provider_payment_method_id", nullable = false)
    val providerPaymentMethodId: String,

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method_type", nullable = false)
    val paymentMethodType: PaymentMethodType = PaymentMethodType.BANK_CARD,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: SavedPaymentMethodStatus = SavedPaymentMethodStatus.PENDING_BINDING,

    @Enumerated(EnumType.STRING)
    @Column(name = "deactivation_reason")
    var deactivationReason: PaymentMethodDeactivationReason? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "usage_type", nullable = false)
    var usageType: UsageType = UsageType.CIT_ONLY,

    @Enumerated(EnumType.STRING)
    @Column(name = "binding_source", nullable = false)
    val bindingSource: BindingSource = BindingSource.PAYMENT,

    @Column(name = "card_type")
    var cardType: String? = null,

    @Column(name = "card_last4")
    var cardLast4: String? = null,

    @Column(name = "card_expiry_month")
    var cardExpiryMonth: Int? = null,

    @Column(name = "card_expiry_year")
    var cardExpiryYear: Int? = null,

    @Column(name = "is_default", nullable = false)
    var isDefault: Boolean = false,

    @Column(name = "consent_given_at")
    var consentGivenAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "consent_source")
    var consentSource: ConsentSource? = null,

    @Column(name = "consent_ip")
    var consentIp: String? = null,

    @Column(name = "consent_user_agent")
    var consentUserAgent: String? = null,

    @Column(name = "activated_at")
    var activatedAt: Instant? = null,

    @Column(name = "deactivated_at")
    var deactivatedAt: Instant? = null,

    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null,

    @Column(name = "last_autopay_attempt_at")
    var lastAutopayAttemptAt: Instant? = null,

    @Column(name = "last_autopay_failure_reason")
    var lastAutopayFailureReason: String? = null,

    @Column(name = "device_id_at_binding")
    var deviceIdAtBinding: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
