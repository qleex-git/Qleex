package com.qleex.payments.repository

import com.qleex.payments.entity.SavedPaymentMethod
import com.qleex.payments.enums.SavedPaymentMethodStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface SavedPaymentMethodRepository : JpaRepository<SavedPaymentMethod, UUID> {

    fun findByUserId(userId: UUID): List<SavedPaymentMethod>

    @Query(
        "SELECT m FROM SavedPaymentMethod m WHERE m.user.id = :userId AND m.status = 'ACTIVE'"
    )
    fun findActiveByUserId(userId: UUID): List<SavedPaymentMethod>

    fun findByUserIdAndId(userId: UUID, id: UUID): SavedPaymentMethod?

    @Query(
        "SELECT m FROM SavedPaymentMethod m WHERE m.user.id = :userId AND m.id = :id AND m.status = 'ACTIVE'"
    )
    fun findActiveByUserIdAndId(userId: UUID, id: UUID): SavedPaymentMethod?

    fun findByProviderPaymentMethodId(providerPaymentMethodId: String): SavedPaymentMethod?

    @Query(
        "SELECT m FROM SavedPaymentMethod m WHERE m.user.id = :userId AND m.status = :status AND m.isDefault = true"
    )
    fun findDefaultByUserIdAndStatus(userId: UUID, status: SavedPaymentMethodStatus): SavedPaymentMethod?

    @Query(
        """SELECT m FROM SavedPaymentMethod m
           WHERE m.user.id = :userId AND m.status = 'ACTIVE'
           AND m.cardType = :cardType AND m.cardLast4 = :cardLast4
           AND m.cardExpiryMonth = :cardExpiryMonth AND m.cardExpiryYear = :cardExpiryYear"""
    )
    fun findActiveDuplicate(
        userId: UUID,
        cardType: String,
        cardLast4: String,
        cardExpiryMonth: Int,
        cardExpiryYear: Int,
    ): SavedPaymentMethod?
}
