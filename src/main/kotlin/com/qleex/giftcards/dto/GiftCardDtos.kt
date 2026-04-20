package com.qleex.giftcards.dto

import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class GiftCardDto(
    val id: UUID,
    val code: String,
    val amount: Int,
    val balance: Int,
    val status: GiftCardStatus,
    val recipientName: String?,
    val message: String?,
    val masterName: String?,
    val purchasedAt: Instant?,
    val expiresAt: Instant,
    val isRedeemed: Boolean,
) {
    companion object {
        fun from(g: GiftCard) = GiftCardDto(
            id = g.id!!,
            code = g.code,
            amount = (g.amountKopecks / 100).toInt(),
            balance = (g.balanceKopecks / 100).toInt(),
            status = g.status,
            recipientName = g.recipientName,
            message = g.message,
            masterName = g.master?.displayName,
            purchasedAt = g.purchasedAt,
            expiresAt = g.expiresAt,
            isRedeemed = g.redeemedBy != null,
        )
    }
}

data class PurchaseGiftCardDto(
    @field:Min(1000) @field:Max(50000) val amount: Int,
    val recipientEmail: String? = null,
    val recipientPhone: String? = null,
    @field:Size(max = 100) val recipientName: String? = null,
    @field:Size(max = 500) val message: String? = null,
    val masterId: UUID? = null,
    val deviceId: String? = null,
)

data class GiftCardCheckDto(val code: String)

data class GiftCardCheckResultDto(
    val balance: Int,
    val status: GiftCardStatus,
    val expiresAt: Instant,
    val masterName: String?,
    val isRedeemed: Boolean,
)

data class GiftCardRedeemDto(val code: String)
