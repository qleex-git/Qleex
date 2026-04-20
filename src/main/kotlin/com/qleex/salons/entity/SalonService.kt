package com.qleex.salons.entity

import com.qleex.masters.enums.ServiceCategory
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
@Table(name = "salon_services")
class SalonService(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_id", nullable = false)
    val salon: Salon,

    @Column(nullable = false)
    var name: String,

    @Column(name = "price_kopecks", nullable = false)
    var priceKopecks: Long,

    @Column(name = "duration_minutes", nullable = false)
    var durationMinutes: Int = 60,

    @Enumerated(EnumType.STRING)
    @Column
    var category: ServiceCategory? = null,

    @Column
    var description: String? = null,

    @Column(name = "auto_confirm", nullable = false)
    var autoConfirm: Boolean = false,

    @Column(name = "aftercare_text")
    var aftercareText: String? = null,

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
