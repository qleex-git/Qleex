package com.qleex.payments.repository

import com.qleex.payments.entity.CardBindingIntent
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface CardBindingIntentRepository : JpaRepository<CardBindingIntent, UUID> {

    fun findByUserIdAndId(userId: UUID, id: UUID): CardBindingIntent?

    @Query(
        "SELECT i FROM CardBindingIntent i WHERE i.externalPaymentId = :externalPaymentId AND i.status = 'PENDING'"
    )
    fun findPendingByExternalPaymentId(externalPaymentId: String): CardBindingIntent?

    @Query(
        "SELECT i FROM CardBindingIntent i WHERE i.status = 'PENDING' AND i.expiresAt < :now"
    )
    fun findExpiredPendingIntents(now: Instant): List<CardBindingIntent>
}
