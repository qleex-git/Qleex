package com.qleex.payments.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.payments.enums.PayoutMethod
import com.qleex.payments.payout.enums.VerificationStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.OneToOne
import jakarta.persistence.Table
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

    @Column(name = "inn")
    var inn: String? = null,

    @Column(name = "phone")
    var phone: String? = null,

    @Column(name = "card_number_encrypted")
    var cardNumberEncrypted: String? = null,

    @Column(name = "bank_account_encrypted")
    var bankAccountEncrypted: String? = null,

    @Column(name = "bik")
    var bik: String? = null,

    @Column(name = "is_self_employed", nullable = false)
    var isSelfEmployed: Boolean = false,

    @Enumerated(EnumType.STRING)
    @Column(name = "verification_status", nullable = false)
    var verificationStatus: VerificationStatus = VerificationStatus.UNVERIFIED,

    @Column(name = "verified_at")
    var verifiedAt: Instant? = null,

    @Column(name = "verification_error")
    var verificationError: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
