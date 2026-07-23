package com.qleex.salons.entity

import com.qleex.salons.enums.SalonResourceKind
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

/**
 * A bookable non-human resource of a salon — a room, chair or piece of equipment.
 * Orthogonal to [SalonMaster]: the same room serves different masters at different
 * times, so a booking references a resource through its own optional FK
 * (`bookings.salon_resource_id`, V87), not through the master.
 *
 * Double-booking of a resource is guarded at the DB level by the partial EXCLUDE
 * constraint `no_resource_double_booking` (V87), mirroring the master/salon-master
 * guards — the engine never has to police it.
 */
@Entity
@Table(name = "salon_resources")
class SalonResource(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_id", nullable = false)
    val salon: Salon,

    @Column(nullable = false)
    var name: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var kind: SalonResourceKind = SalonResourceKind.ROOM,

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
