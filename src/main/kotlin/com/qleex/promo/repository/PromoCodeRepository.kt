package com.qleex.promo.repository

import com.qleex.promo.entity.PromoCode
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.enums.PromoCodeType
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface PromoCodeRepository : JpaRepository<PromoCode, UUID> {

    fun findByCode(code: String): PromoCode?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PromoCode p WHERE p.code = :code")
    fun findByCodeForUpdate(code: String): PromoCode?

    fun findAllByOwnerIdAndStatus(ownerId: UUID, status: PromoCodeStatus): List<PromoCode>

    /**
     * The at-most-one personal code of a given type. Backed by the partial unique
     * index `uq_promo_referral_friend_owner` (V79) for REFERRAL_FRIEND, so the
     * lazy creation in [com.qleex.referral.ReferralService] is race-safe.
     */
    fun findFirstByOwnerIdAndTypeAndStatus(
        ownerId: UUID,
        type: PromoCodeType,
        status: PromoCodeStatus,
    ): PromoCode?

    @Query(
        """
        SELECT p FROM PromoCode p
        WHERE p.status = 'ACTIVE'
          AND p.owner IS NULL
          AND p.validFrom <= :now
          AND (p.validUntil IS NULL OR p.validUntil > :now)
        """
    )
    fun findActiveGlobalCodes(now: Instant): List<PromoCode>

    @Query(
        """
        SELECT p FROM PromoCode p
        WHERE p.owner.id = :ownerId
        ORDER BY p.status ASC, p.createdAt DESC
        """
    )
    fun findAllByOwnerId(ownerId: UUID): List<PromoCode>
}
