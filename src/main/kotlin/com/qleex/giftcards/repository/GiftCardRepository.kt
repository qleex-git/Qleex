package com.qleex.giftcards.repository

import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface GiftCardRepository : JpaRepository<GiftCard, UUID> {
    fun findByCode(code: String): GiftCard?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM GiftCard g WHERE g.code = :code")
    fun findByCodeForUpdate(@Param("code") code: String): GiftCard?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT g FROM GiftCard g WHERE g.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): GiftCard?

    fun findByPurchaserIdOrderByCreatedAtDesc(purchaserId: UUID): List<GiftCard>
    fun findByRedeemedByIdOrderByRedeemedAtDesc(redeemedById: UUID): List<GiftCard>

    @Query("SELECT g FROM GiftCard g WHERE g.status IN :statuses AND g.expiresAt < :now")
    fun findExpired(@Param("statuses") statuses: List<GiftCardStatus>, @Param("now") now: Instant): List<GiftCard>
}
