package com.qleex.waitlist.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.users.entity.User
import com.qleex.waitlist.enums.WaitlistEntryStatus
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
import jakarta.persistence.Version
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@Entity
@Table(name = "waitlist_entries")
class WaitlistEntry(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @Column(name = "desired_date", nullable = false)
    val desiredDate: LocalDate,

    @Column(name = "desired_time_from")
    val desiredTimeFrom: LocalTime? = null,

    @Column(name = "desired_time_to")
    val desiredTimeTo: LocalTime? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: WaitlistEntryStatus = WaitlistEntryStatus.ACTIVE,

    @Column(name = "offered_at")
    var offeredAt: Instant? = null,

    @Column(name = "offer_expires_at")
    var offerExpiresAt: Instant? = null,

    @Column(name = "booked_at")
    var bookedAt: Instant? = null,

    @Column(name = "cancelled_at")
    var cancelledAt: Instant? = null,

    @Column(name = "converted_booking_id")
    var convertedBookingId: UUID? = null,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Version
    var version: Long = 0,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
