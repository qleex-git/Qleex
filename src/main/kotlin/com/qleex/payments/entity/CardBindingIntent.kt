package com.qleex.payments.entity

import com.qleex.payments.enums.PaymentProvider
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
@Table(name = "card_binding_intents")
class CardBindingIntent(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "device_id")
    val deviceId: String? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val provider: PaymentProvider = PaymentProvider.STUB,

    @Column(name = "provider_idempotence_key", nullable = false)
    val providerIdempotenceKey: UUID,

    @Column(name = "external_payment_id")
    var externalPaymentId: String? = null,

    @Column(nullable = false)
    var status: String = "PENDING",

    @Column(name = "consent_given_at", nullable = false)
    val consentGivenAt: Instant = Instant.now(),

    @Column(name = "consent_ip")
    val consentIp: String? = null,

    @Column(name = "consent_user_agent")
    val consentUserAgent: String? = null,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "completed_at")
    var completedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
