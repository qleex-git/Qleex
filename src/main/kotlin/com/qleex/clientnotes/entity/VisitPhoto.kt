package com.qleex.clientnotes.entity

import com.qleex.bookings.entity.Booking
import com.qleex.clientnotes.enums.VisitPhotoStatus
import com.qleex.clientnotes.enums.VisitPhotoType
import com.qleex.masters.entity.MasterProfile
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
@Table(name = "visit_photos")
class VisitPhoto(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false)
    val booking: Booking,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val type: VisitPhotoType,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: VisitPhotoStatus = VisitPhotoStatus.PENDING,

    @Column(name = "photo_url")
    var photoUrl: String? = null,

    @Column(name = "storage_key", nullable = false)
    val storageKey: String,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
