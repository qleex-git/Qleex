package com.qleex.masters.entity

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
@Table(name = "master_services")
class MasterService(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    var name: String,

    @Column(name = "price_kopecks", nullable = false)
    var priceKopecks: Long,

    @Column(name = "duration_minutes", nullable = false)
    var durationMinutes: Int,

    @Enumerated(EnumType.STRING)
    @Column(name = "category")
    var category: ServiceCategory? = null,

    @Column(name = "description")
    var description: String? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "auto_confirm", nullable = false)
    var autoConfirm: Boolean = false,

    @Column(name = "aftercare_text")
    var aftercareText: String? = null,

    /**
     * Declared rebooking cadence for this service, in DAYS (nails ~21, colour ~42,
     * haircut ~56). `null` = not declared; never defaulted to a guess.
     * Consumed by the retention engine as a fallback — see [com.qleex.retention.RebookIntervalResolver].
     */
    @Column(name = "rebook_interval_days")
    var rebookIntervalDays: Int? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
