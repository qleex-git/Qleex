package com.qleex.inventory.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * #11 Инкр.2 — a snapshot of the material cost (COGS) one service line of a completed booking consumed.
 * Plain-UUID refs (not associations) — the deduction handler already has the ids and analytics joins by
 * column. The cost is snapshotted at completion and never recomputed from the current BOM.
 */
@Entity
@Table(name = "material_consumptions")
class MaterialConsumption(
    @Column(name = "booking_id")
    val bookingId: UUID?,

    @Column(name = "master_id", nullable = false)
    val masterId: UUID,

    @Column(name = "service_id")
    val serviceId: UUID?,

    @Column(name = "material_cost_kopecks", nullable = false)
    val materialCostKopecks: Long,

    @Column(name = "consumed_at", nullable = false, updatable = false)
    val consumedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
