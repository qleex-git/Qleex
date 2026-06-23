package com.qleex.inventory.entity

import com.qleex.masters.entity.MasterProfile
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.time.Instant
import java.util.UUID

/**
 * #11 — a master's consumable material with cost + on-hand stock. Money in kopecks (Long);
 * stock in integer milliunits (1 unit = 1000 milliunits — like kopecks, no float drift on decrement).
 */
@Entity
@Table(name = "inventory_items")
class InventoryItem(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    var name: String,

    @Column(nullable = false)
    var unit: String,

    @Column(name = "unit_cost_kopecks", nullable = false)
    var unitCostKopecks: Long = 0,

    @Column(name = "stock_milliunits", nullable = false)
    var stockMilliunits: Long = 0,

    @Column(name = "low_stock_threshold_milliunits")
    var lowStockThresholdMilliunits: Long? = null,

    @Column(name = "reorder_point_milliunits")
    var reorderPointMilliunits: Long? = null,

    @Column(name = "expires_at")
    var expiresAt: Instant? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Version
    var version: Long = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
