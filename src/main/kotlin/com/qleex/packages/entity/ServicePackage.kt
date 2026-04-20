package com.qleex.packages.entity

import com.qleex.masters.entity.MasterProfile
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

@Entity
@Table(name = "service_packages")
class ServicePackage(
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @Column(nullable = false) var name: String,
    @Column var description: String? = null,
    @Column(name = "sessions_total", nullable = false) var sessionsTotal: Int,
    @Column(name = "price_kopecks", nullable = false) var priceKopecks: Long,
    @Column(name = "valid_days", nullable = false) var validDays: Int,
    @Column(name = "is_active", nullable = false) var isActive: Boolean = true,
    @Column(name = "sort_order", nullable = false) var sortOrder: Int = 0,
    @Column(name = "created_at", nullable = false, updatable = false) val createdAt: Instant = Instant.now(),

    @Id @GeneratedValue(strategy = GenerationType.UUID) val id: UUID? = null,
)
