package com.qleex.promo.repository

import com.qleex.promo.entity.PromoUsage
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface PromoUsageRepository : JpaRepository<PromoUsage, UUID> {

    fun findByBookingId(bookingId: UUID): PromoUsage?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM PromoUsage u WHERE u.booking.id = :bookingId")
    fun findByBookingIdForUpdate(bookingId: UUID): PromoUsage?

    @Query(
        """
        SELECT COUNT(u) FROM PromoUsage u
        WHERE u.promoCode.id = :codeId AND u.status IN (com.qleex.promo.enums.PromoUsageStatus.APPLIED, com.qleex.promo.enums.PromoUsageStatus.CONSUMED)
        """
    )
    fun countEffectiveUses(codeId: UUID): Long

    @Query(
        """
        SELECT COUNT(u) FROM PromoUsage u
        WHERE u.promoCode.id = :codeId AND u.user.id = :userId AND u.status IN (com.qleex.promo.enums.PromoUsageStatus.APPLIED, com.qleex.promo.enums.PromoUsageStatus.CONSUMED)
        """
    )
    fun countEffectiveUsesByUser(codeId: UUID, userId: UUID): Long

    @Query(
        """
        SELECT u FROM PromoUsage u
        WHERE u.promoCode.id = :codeId AND u.user.id = :userId
        ORDER BY u.createdAt DESC
        """
    )
    fun findByPromoCodeIdAndUserId(codeId: UUID, userId: UUID): List<PromoUsage>
}
