package com.qleex.inventory.entity

import com.qleex.inventory.enums.StockMovementType
import com.qleex.masters.entity.MasterProfile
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
 * #11 — append-only stock-ledger row: one per change to an item's on-hand stock (receipt, consumption,
 * adjustment). `InventoryItem.stockMilliunits` stays the canonical running balance (mutated under
 * @Version); this ledger is the audit trail. `balanceAfterMilliunits` snapshots the resulting balance so
 * the ledger is self-verifying (latest row's balance == item.stockMilliunits → reconciled). Quantity is
 * SIGNED milliunits (+ receipt, − consumption, ± adjustment). Money in kopecks (Long).
 */
@Entity
@Table(name = "stock_movements")
class StockMovement(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "inventory_item_id", nullable = false)
    val item: InventoryItem,

    @Column(name = "movement_type", nullable = false)
    @Enumerated(EnumType.STRING)
    val type: StockMovementType,

    @Column(name = "quantity_delta_milliunits", nullable = false)
    val quantityDeltaMilliunits: Long,

    @Column(name = "balance_after_milliunits", nullable = false)
    val balanceAfterMilliunits: Long,

    @Column(name = "unit_cost_kopecks")
    val unitCostKopecks: Long? = null,

    @Column(name = "reference_id")
    val referenceId: UUID? = null,

    @Column(name = "supplier_id")
    val supplierId: UUID? = null,

    @Column(name = "note")
    val note: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
