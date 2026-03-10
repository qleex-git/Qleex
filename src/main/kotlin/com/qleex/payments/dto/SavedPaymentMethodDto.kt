package com.qleex.payments.dto

import com.qleex.payments.entity.SavedPaymentMethod
import java.time.Instant
import java.util.UUID

data class SavedPaymentMethodDto(
    val id: UUID,
    val paymentMethodType: String,
    val cardType: String?,
    val cardLast4: String?,
    val cardExpiryMonth: Int?,
    val cardExpiryYear: Int?,
    val isDefault: Boolean,
    val lastUsedAt: Instant?,
    val createdAt: Instant,
) {
    companion object {
        fun from(entity: SavedPaymentMethod) = SavedPaymentMethodDto(
            id = entity.id!!,
            paymentMethodType = entity.paymentMethodType.name,
            cardType = entity.cardType,
            cardLast4 = entity.cardLast4,
            cardExpiryMonth = entity.cardExpiryMonth,
            cardExpiryYear = entity.cardExpiryYear,
            isDefault = entity.isDefault,
            lastUsedAt = entity.lastUsedAt,
            createdAt = entity.createdAt,
        )
    }
}
