package com.qleex.salons.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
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
@Table(name = "salon_master_services")
class SalonMasterService(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_master_id", nullable = false)
    val salonMaster: SalonMaster,

    @Column(nullable = false)
    var name: String,

    @Column(name = "price_kopecks", nullable = false)
    var priceKopecks: Int,

    @Column(name = "duration_minutes", nullable = false)
    var durationMinutes: Int = 60,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
