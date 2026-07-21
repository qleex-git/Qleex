package com.qleex.referral.repository

import com.qleex.referral.entity.Referral
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface ReferralRepository : JpaRepository<Referral, UUID> {

    /** Backed by `uq_referrals_invitee` — an invitee is attributed exactly once, forever. */
    fun findByInviteeId(inviteeId: UUID): Referral?

    fun findAllByReferrerIdOrderByCreatedAtDesc(referrerId: UUID): List<Referral>

    /** Пожизненное число выплаченных наград реферера — потолок масштаба злоупотребления. */
    @Query("SELECT COUNT(r) FROM Referral r WHERE r.referrer.id = :referrerId AND r.status = 'REWARDED'")
    fun countRewardedByReferrer(referrerId: UUID): Long

    /**
     * Награды за скользящее окно — потолок СКОРОСТИ. Считаем по `rewardedAt`, а не по
     * `createdAt`: злоупотребление измеряется моментом выплаты, а не датой привязки.
     */
    @Query(
        "SELECT COUNT(r) FROM Referral r " +
            "WHERE r.referrer.id = :referrerId AND r.status = 'REWARDED' AND r.rewardedAt >= :since",
    )
    fun countRewardedByReferrerSince(referrerId: UUID, since: Instant): Long
}
