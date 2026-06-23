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
 * #11 Фаза 1 — a master's supplier/поставщик. Referenced by RECEIPT stock movements (закуп) so a
 * master can see purchase history per supplier. Master-scoped; soft-deleted via [isActive].
 */
@Entity
@Table(name = "suppliers")
class Supplier(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(nullable = false)
    var name: String,

    @Column(name = "contact")
    var contact: String? = null,

    @Column(name = "note")
    var note: String? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
