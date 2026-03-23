package com.qleex.notifications.push.entity

import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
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
@Table(name = "push_delivery_attempts")
class PushDeliveryAttempt(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivery_id", nullable = false)
    val delivery: NotificationDelivery,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "push_endpoint_id", nullable = false)
    val pushEndpoint: PushEndpoint,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: DeliveryStatus,

    @Column(name = "provider_status")
    var providerStatus: Int? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_class")
    var failureClass: FailureClass? = null,

    @Column(name = "error_message")
    var errorMessage: String? = null,

    @Column(name = "attempted_at", nullable = false, updatable = false)
    val attemptedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
