package com.qleex.promo.dto

import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeType
import com.qleex.promo.enums.PromoValidationFailure
import jakarta.validation.constraints.NotBlank
import java.time.Instant
import java.util.UUID

data class ValidatePromoCodeDto(
    @field:NotBlank val code: String,
    val serviceId: UUID,
    val masterId: UUID,
    val paymentMode: PaymentMode? = null,
    val additionalServiceIds: List<UUID>? = null,
)

data class PromoValidationResultDto(
    val valid: Boolean,
    val code: String,
    val discountRubles: Int = 0,
    val discountKopecks: Long = 0L,
    val reasonCode: PromoValidationFailure? = null,
    val promoCodeId: UUID? = null,
    val discountType: DiscountType? = null,
    val discountLabel: String? = null,
)

data class UserPromoCodeDto(
    val id: UUID,
    val code: String,
    val type: PromoCodeType,
    val typeLabel: String,
    val discountLabel: String,
    val minOrderRubles: Int,
    val validUntil: Instant?,
    val usedAt: Instant?,
    val availability: String,
    val canApplyNow: Boolean,
)

data class BookingPromoDto(
    val code: String,
    val discountRubles: Int,
    val promoCodeId: UUID,
)

data class CreatePromoCodeDto(
    @field:NotBlank val code: String,
    val type: PromoCodeType,
    val discountType: DiscountType,
    val discountValue: Int,
    val discountCapKopecks: Long? = null,
    val minOrderKopecks: Long = 100_000L,
    val maxUsesTotal: Int? = null,
    val maxUsesPerUser: Int = 1,
    val ownerUserId: UUID? = null,
    val validFrom: Instant? = null,
    val validUntil: Instant? = null,
    val description: String? = null,
)

data class AdminPromoCodeDto(
    val id: UUID,
    val code: String,
    val type: PromoCodeType,
    val discountType: DiscountType,
    val discountValue: Int,
    val discountCapKopecks: Long?,
    val minOrderKopecks: Long,
    val maxUsesTotal: Int?,
    val maxUsesPerUser: Int,
    val status: String,
    val ownerUserId: UUID?,
    val validFrom: Instant,
    val validUntil: Instant?,
    val description: String?,
    val effectiveUses: Long,
    val createdAt: Instant,
)

data class UpdatePromoCodeStatusDto(
    val status: String,
)
