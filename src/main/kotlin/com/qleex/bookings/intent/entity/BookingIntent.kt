package com.qleex.bookings.intent.entity

import com.qleex.bookings.intent.enums.BookingIntentStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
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
@Table(name = "booking_intents")
class BookingIntent(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @Column(name = "variant_id")
    val variantId: UUID? = null,

    @Column(name = "desired_start", nullable = false)
    val desiredStart: Instant,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: BookingIntentStatus = BookingIntentStatus.ACTIVE,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Column(name = "notified_at")
    var notifiedAt: Instant? = null,

    @Column(name = "notification_attempts", nullable = false)
    var notificationAttempts: Int = 0,

    @Column(name = "converted_at")
    var convertedAt: Instant? = null,

    @Column(name = "converted_booking_id")
    var convertedBookingId: UUID? = null,

    @Column(name = "dismissed_at")
    var dismissedAt: Instant? = null,

    @Id @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
