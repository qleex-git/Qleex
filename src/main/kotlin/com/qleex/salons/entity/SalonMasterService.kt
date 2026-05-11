package com.qleex.salons.entity

import com.qleex.masters.entity.MasterService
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

/**
 * Join table: links a SalonMaster to a SalonService (catalog entry)
 * with optional price/duration overrides.
 */
@Entity
@Table(name = "salon_master_services")
class SalonMasterService(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_master_id", nullable = false)
    val salonMaster: SalonMaster,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_service_id", nullable = false)
    val salonService: SalonService,

    // Phase 12 audit-2026-05-09: FK resolved at assignment time to eliminate
    // name-based fuzzy match in SalonBookingService. Nullable for legacy rows
    // (backfill via re-assignment or a future migration).
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_service_id")
    var masterService: MasterService? = null,

    @Column(name = "price_kopecks_override")
    var priceKopecksOverride: Long? = null,

    @Column(name = "duration_minutes_override")
    var durationMinutesOverride: Int? = null,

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
) {
    /** Effective price: override if set, otherwise catalog price. */
    fun effectivePriceKopecks(): Long = priceKopecksOverride ?: salonService.priceKopecks

    /** Effective duration: override if set, otherwise catalog duration. */
    fun effectiveDurationMinutes(): Int = durationMinutesOverride ?: salonService.durationMinutes

    /** Service name from catalog. */
    fun name(): String = salonService.name
}
