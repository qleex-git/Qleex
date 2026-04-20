package com.qleex.packages.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.payments.entity.Payment
import com.qleex.users.entity.User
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
@Table(name = "client_packages")
class ClientPackage(
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "package_id", nullable = false)
    val packageDef: ServicePackage,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @Column(name = "sessions_total", nullable = false) val sessionsTotal: Int,
    @Column(name = "sessions_remaining", nullable = false) var sessionsRemaining: Int,
    @Column(name = "price_kopecks", nullable = false) val priceKopecks: Long,

    @Enumerated(EnumType.STRING) @Column(nullable = false)
    var status: ClientPackageStatus = ClientPackageStatus.ACTIVE,

    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "payment_id")
    var payment: Payment? = null,

    @Column(name = "purchased_at", nullable = false) val purchasedAt: Instant = Instant.now(),
    @Column(name = "expires_at", nullable = false) val expiresAt: Instant,
    @Column(name = "completed_at") var completedAt: Instant? = null,

    @Id @GeneratedValue(strategy = GenerationType.UUID) val id: UUID? = null,
)
