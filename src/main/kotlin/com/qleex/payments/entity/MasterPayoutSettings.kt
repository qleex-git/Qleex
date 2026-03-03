package com.qleex.payments.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.payments.enums.PayoutMethod
import jakarta.persistence.*
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "master_payout_settings")
class MasterPayoutSettings(
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false, unique = true)
    val master: MasterProfile,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var method: PayoutMethod = PayoutMethod.CARD,

    @Column(name = "details_encrypted")
    var detailsEncrypted: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
