package com.qleex.promo.entity

import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.enums.PromoCodeType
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
@Table(name = "promo_codes")
class PromoCode(
    @Column(nullable = false, unique = true)
    val code: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val type: PromoCodeType,

    @Enumerated(EnumType.STRING)
    @Column(name = "discount_type", nullable = false)
    val discountType: DiscountType,

    @Column(name = "discount_value", nullable = false)
    // DB column is bigint; FIXED promos store kopecks, so Long avoids silent
    // truncation above ~21.4M ₽ (project rule: money is Long, never Int).
    val discountValue: Long,

    @Column(name = "discount_cap_kopecks")
    val discountCapKopecks: Long? = null,

    @Column(name = "min_order_kopecks", nullable = false)
    val minOrderKopecks: Long = 100_000L,

    @Column(name = "max_uses_total")
    val maxUsesTotal: Int? = null,

    @Column(name = "max_uses_per_user", nullable = false)
    val maxUsesPerUser: Int = 1,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: PromoCodeStatus = PromoCodeStatus.ACTIVE,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_user_id")
    val owner: User? = null,

    @Column(name = "valid_from", nullable = false)
    val validFrom: Instant = Instant.now(),

    @Column(name = "valid_until")
    val validUntil: Instant? = null,

    @Column
    val description: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
