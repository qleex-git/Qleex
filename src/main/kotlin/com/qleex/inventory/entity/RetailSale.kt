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
import java.time.Instant
import java.util.UUID

/**
 * #11 Фаза 1 — a retail product sale (the master sold an inventory item to a client). The stock side
 * is a SALE [StockMovement]; this row holds the REVENUE (`totalKopecks`), which is unioned into the
 * master's realized income alongside completed bookings. Money in kopecks (Long), qty in milliunits.
 */
@Entity
@Table(name = "retail_sales")
class RetailSale(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "inventory_item_id", nullable = false)
    val item: InventoryItem,

    @Column(name = "quantity_milliunits", nullable = false)
    val quantityMilliunits: Long,

    @Column(name = "unit_price_kopecks", nullable = false)
    val unitPriceKopecks: Long,

    @Column(name = "total_kopecks", nullable = false)
    val totalKopecks: Long,

    @Column(name = "client_id")
    val clientId: UUID? = null,

    @Column(name = "sold_at", nullable = false)
    val soldAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
