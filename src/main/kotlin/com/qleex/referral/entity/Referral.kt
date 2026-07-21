package com.qleex.referral.entity

import com.qleex.bookings.entity.Booking
import com.qleex.promo.entity.PromoCode
import com.qleex.referral.enums.ReferralStatus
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

/**
 * Граф «кто кого привёл». Денежная часть живёт в `promo_codes` — здесь только
 * ссылки на код-приглашение и на выпущенный код-награду, чтобы не заводить
 * параллельную скидочную механику.
 */
@Entity
@Table(name = "referrals")
class Referral(
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "referrer_user_id", nullable = false)
    val referrer: User,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invitee_user_id", nullable = false)
    val invitee: User,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invite_promo_code_id", nullable = false)
    val invitePromoCode: PromoCode,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: ReferralStatus = ReferralStatus.ATTRIBUTED,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reward_promo_code_id")
    var rewardPromoCode: PromoCode? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "qualifying_booking_id")
    var qualifyingBooking: Booking? = null,

    @Column(name = "attributed_at", nullable = false)
    val attributedAt: Instant = Instant.now(),

    @Column(name = "qualified_at")
    var qualifiedAt: Instant? = null,

    @Column(name = "rewarded_at")
    var rewardedAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
