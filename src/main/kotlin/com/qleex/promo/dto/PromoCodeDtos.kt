package com.qleex.promo.dto

import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeType
import com.qleex.promo.enums.PromoValidationFailure
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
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
    // M2 — Long. discountKopecks (computed from BookingService) is already Long;
    // the Rubles field was Int, which silently truncates for promo discounts
    // > 21 475 ₽ (B2B / corporate promo). Project invariant: money is Long.
    val discountRubles: Long = 0L,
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
    // M2 — Long. Min-order check needs same domain as the price it's compared
    // against (also Long). Int kept reaching here only because minOrderKopecks
    // was capped at ~1_000_000_000 — defensive; still wrong shape.
    val minOrderRubles: Long,
    val validUntil: Instant?,
    val usedAt: Instant?,
    val availability: String,
    val canApplyNow: Boolean,
)

data class BookingPromoDto(
    val code: String,
    // M2 — Long.
    val discountRubles: Long,
    val promoCodeId: UUID,
)

data class CreatePromoCodeDto(
    @field:NotBlank val code: String,
    val type: PromoCodeType,
    val discountType: DiscountType,
    // LOW — reject a negative/zero discount at the controller boundary (clean 400) rather
    // than only at the DB CHECK chk_discount_value_positive (raw 500). PERCENT ≤ 100 is
    // left to the DB CHECK chk_percent_range: a bean @Max here would wrongly cap a FIXED
    // (kopecks) discount at 100.
    @field:Positive val discountValue: Long,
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
    val discountValue: Long,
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
