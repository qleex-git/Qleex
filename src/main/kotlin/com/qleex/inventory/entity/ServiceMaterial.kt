package com.qleex.inventory.entity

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
 * #11 — a Bill-of-Materials line: how much of one [InventoryItem] a service consumes per render.
 * One row per (service, item); quantity in milliunits.
 */
@Entity
@Table(name = "service_materials")
class ServiceMaterial(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "inventory_item_id", nullable = false)
    val inventoryItem: InventoryItem,

    @Column(name = "quantity_milliunits", nullable = false)
    var quantityMilliunits: Long,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
