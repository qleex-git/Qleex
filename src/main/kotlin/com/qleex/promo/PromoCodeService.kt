package com.qleex.promo

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.payments.enums.PaymentMode
import com.qleex.promo.dto.PromoValidationResultDto
import com.qleex.promo.dto.UserPromoCodeDto
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.entity.PromoUsage
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.enums.PromoCodeType
import com.qleex.promo.enums.PromoUsageStatus
import com.qleex.promo.enums.PromoValidationFailure
import com.qleex.promo.repository.PromoCodeRepository
import com.qleex.promo.repository.PromoUsageRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

data class ApplyPromoResult(
    val promoCode: PromoCode,
    val discountKopecks: Long,
)

@Service
class PromoCodeService(
    private val promoCodeRepository: PromoCodeRepository,
    private val promoUsageRepository: PromoUsageRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val codePattern = Regex("^[A-Z0-9_-]{3,32}$")

    /**
     * L2 — `validate(...)` is **advisory only**. The result is correct at
     * the moment of the call, but the underlying `countEffectiveUses` /
     * `countEffectiveUsesByUser` queries do NOT take any row lock, so the
     * cap can be exceeded by a concurrent claim between this call and the
     * subsequent [com.qleex.bookings.BookingService] createBooking. The
     * authoritative check is `validateOrThrow` (line 272), which runs
     * under `findByCodeForUpdate` (pessimistic lock) inside the booking
     * transaction.
     *
     * UX implication: a user may see a green "promo valid" indicator on
     * the booking-confirm screen and then receive `MAX_USES_REACHED` on
     * submit. Frontend handles this gracefully via the error envelope.
     * No correctness gap — the worst case is a friendly retry prompt.
     */
    fun validate(
        userId: UUID,
        code: String,
        serviceId: UUID,
        masterId: UUID,
        paymentMode: PaymentMode? = null,
        additionalServiceIds: List<UUID>? = null,
    ): PromoValidationResultDto {
        val normalized = code.uppercase().trim()
        if (!codePattern.matches(normalized)) {
            return invalidResult(normalized, PromoValidationFailure.NOT_FOUND)
        }

        val promo = promoCodeRepository.findByCode(normalized)
            ?: return invalidResult(normalized, PromoValidationFailure.NOT_FOUND)

        val now = Instant.now(clock)

        if (promo.status != PromoCodeStatus.ACTIVE) {
            return invalidResult(normalized, PromoValidationFailure.DISABLED)
        }
        if (now.isBefore(promo.validFrom)) {
            return invalidResult(normalized, PromoValidationFailure.NOT_ACTIVE_YET)
        }
        if (promo.validUntil != null && !now.isBefore(promo.validUntil)) {
            return invalidResult(normalized, PromoValidationFailure.EXPIRED)
        }
        if (promo.owner != null && promo.owner.id == userId && promo.type == PromoCodeType.REFERRAL_FRIEND) {
            return invalidResult(normalized, PromoValidationFailure.SELF_USE_NOT_ALLOWED)
        }
        if (paymentMode != null && paymentMode != PaymentMode.FULL_CARD) {
            return invalidResult(normalized, PromoValidationFailure.FULL_CARD_REQUIRED)
        }
        if (promo.maxUsesTotal != null && promoUsageRepository.countEffectiveUses(promo.id!!) >= promo.maxUsesTotal) {
            return invalidResult(normalized, PromoValidationFailure.MAX_USES_REACHED)
        }
        if (promoUsageRepository.countEffectiveUsesByUser(promo.id!!, userId) >= promo.maxUsesPerUser) {
            return invalidResult(normalized, PromoValidationFailure.ALREADY_USED)
        }

        val servicePriceKopecks = if (!additionalServiceIds.isNullOrEmpty()) {
            val allIds = listOf(serviceId) + additionalServiceIds
            allIds.mapNotNull { masterServiceRepository.findByIdAndMasterId(it, masterId)?.priceKopecks }.sum()
        } else {
            masterServiceRepository.findByIdAndMasterId(serviceId, masterId)?.priceKopecks ?: 0
        }

        if (servicePriceKopecks < promo.minOrderKopecks) {
            return invalidResult(normalized, PromoValidationFailure.MIN_ORDER_NOT_MET)
        }

        val discount = calculateDiscount(promo, servicePriceKopecks)

        return PromoValidationResultDto(
            valid = true,
            code = promo.code,
            // M2 — Long arithmetic. See PromoCodeDtos.kt for the project-wide
            // "money is Long, never Int" invariant rationale.
            discountRubles = discount / 100,
            discountKopecks = discount,
            promoCodeId = promo.id,
            discountType = promo.discountType,
            discountLabel = formatDiscountLabel(promo),
        )
    }

    fun calculateDiscount(promoCode: PromoCode, servicePriceKopecks: Long): Long {
        val raw: Long = when (promoCode.discountType) {
            DiscountType.PERCENT -> servicePriceKopecks * promoCode.discountValue / 100L
            DiscountType.FIXED -> promoCode.discountValue.toLong()
        }
        val capped = if (promoCode.discountType == DiscountType.PERCENT && promoCode.discountCapKopecks != null) {
            minOf(raw, promoCode.discountCapKopecks)
        } else {
            raw
        }
        return minOf(capped, servicePriceKopecks)
    }

    /**
     * F63: The `maxUsesTotal` check + insert pair is safe via the
     * `findByCodeForUpdate` PESSIMISTIC_WRITE lock on the `PromoCode` row:
     * concurrent appliers serialize at this lock, so the second
     * transaction's `countEffectiveUses` (under PostgreSQL READ COMMITTED)
     * observes the first transaction's committed `PromoUsage` insert and
     * trips the cap. The PromoCode row is the natural serialization point
     * for the global cap — no atomic counter column is required for
     * correctness. A `uses_count` column would be a perf optimization
     * (avoids count-scan growth) and would also let us tighten this with
     * a CHECK constraint as DB-level defense-in-depth, but adding it is a
     * separate migration.
     */
    @Transactional
    fun applyToBooking(userId: UUID, code: String, booking: Booking, servicePriceKopecks: Long): ApplyPromoResult {
        require(booking.id != null) { "Booking must be persisted before applying promo" }

        val normalized = code.uppercase().trim()
        val promo = promoCodeRepository.findByCodeForUpdate(normalized)
            ?: throw BusinessRuleException("Промокод не найден")

        validateOrThrow(userId, promo, servicePriceKopecks, PaymentMode.FULL_CARD)

        val discount = calculateDiscount(promo, servicePriceKopecks)

        promoUsageRepository.save(
            PromoUsage(
                promoCode = promo,
                user = booking.client,
                booking = booking,
                discountKopecks = discount,
            )
        )

        auditService.log(
            "PROMO_CODE_APPLIED", userId, "BOOKING", booking.id.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "promoCodeId" to promo.id,
                    "code" to promo.code,
                    "bookingId" to booking.id,
                    "discountKopecks" to discount,
                    "servicePriceKopecks" to servicePriceKopecks,
                    "discountType" to promo.discountType,
                    "discountValue" to promo.discountValue,
                ),
            ),
        )

        return ApplyPromoResult(promoCode = promo, discountKopecks = discount)
    }

    fun returnOnCancel(bookingId: UUID, financialOutcome: String? = null) {
        val usage = promoUsageRepository.findByBookingId(bookingId) ?: return
        if (usage.status != PromoUsageStatus.APPLIED) return

        usage.status = PromoUsageStatus.RETURNED
        usage.updatedAt = Instant.now(clock)
        promoUsageRepository.save(usage)

        auditService.log(
            "PROMO_CODE_RETURNED", usage.user.id, "BOOKING", bookingId.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "promoCodeId" to usage.promoCode.id,
                    "bookingId" to bookingId,
                    "discountKopecks" to usage.discountKopecks,
                    "previousStatus" to "APPLIED",
                    "newStatus" to "RETURNED",
                    "financialOutcome" to (financialOutcome ?: "unknown"),
                ),
            ),
        )
    }

    fun markConsumed(bookingId: UUID) {
        val usage = promoUsageRepository.findByBookingId(bookingId) ?: return
        if (usage.status != PromoUsageStatus.APPLIED) return

        usage.status = PromoUsageStatus.CONSUMED
        usage.updatedAt = Instant.now(clock)
        promoUsageRepository.save(usage)
    }

    fun getBestForUser(
        userId: UUID,
        serviceId: UUID,
        masterId: UUID,
        paymentMode: PaymentMode = PaymentMode.FULL_CARD,
    ): PromoValidationResultDto? {
        if (paymentMode != PaymentMode.FULL_CARD) return null

        val ownedCodes = promoCodeRepository.findAllByOwnerIdAndStatus(userId, PromoCodeStatus.ACTIVE)
        val globalCodes = promoCodeRepository.findActiveGlobalCodes(Instant.now(clock))

        return (ownedCodes + globalCodes)
            .mapNotNull { code ->
                try {
                    val result = validate(userId, code.code, serviceId, masterId, paymentMode)
                    if (result.valid) result else null
                } catch (_: Exception) {
                    null
                }
            }
            .maxByOrNull { it.discountRubles }
    }

    fun getUserPromoCodes(userId: UUID): List<UserPromoCodeDto> {
        val now = Instant.now(clock)
        val codes = promoCodeRepository.findAllByOwnerId(userId)

        return codes.map { promo ->
            val usages = promoUsageRepository.findByPromoCodeIdAndUserId(promo.id!!, userId)
            val lastUsage = usages.firstOrNull()
            val effectiveUses = promoUsageRepository.countEffectiveUsesByUser(promo.id, userId)

            val isExpired = promo.validUntil != null && !now.isBefore(promo.validUntil)
            val isUsed = effectiveUses >= promo.maxUsesPerUser
            val isDisabled = promo.status != PromoCodeStatus.ACTIVE

            val availability = when {
                isUsed -> "used"
                isExpired || isDisabled -> "expired"
                else -> "active"
            }

            UserPromoCodeDto(
                id = promo.id,
                code = promo.code,
                type = promo.type,
                typeLabel = typeLabel(promo.type),
                discountLabel = formatDiscountLabel(promo),
                minOrderRubles = promo.minOrderKopecks / 100,
                validUntil = promo.validUntil,
                usedAt = lastUsage?.createdAt,
                availability = availability,
                canApplyNow = availability == "active",
            )
        }.sortedWith(
            compareBy<UserPromoCodeDto> {
                when (it.availability) {
                    "active" -> 0
                    "used" -> 1
                    "expired" -> 2
                    else -> 3
                }
            }.thenByDescending { it.canApplyNow }
        )
    }

    private fun validateOrThrow(userId: UUID, promo: PromoCode, servicePriceKopecks: Long, paymentMode: PaymentMode) {
        val now = Instant.now(clock)

        if (promo.status != PromoCodeStatus.ACTIVE) {
            throw BusinessRuleException("Промокод недоступен")
        }
        if (now.isBefore(promo.validFrom)) {
            throw BusinessRuleException("Промокод ещё не активен")
        }
        if (promo.validUntil != null && !now.isBefore(promo.validUntil)) {
            throw BusinessRuleException("Промокод истёк")
        }
        if (promo.owner != null && promo.owner.id == userId && promo.type == PromoCodeType.REFERRAL_FRIEND) {
            throw BusinessRuleException("Нельзя использовать собственный реферальный код")
        }
        if (paymentMode != PaymentMode.FULL_CARD) {
            throw BusinessRuleException("Промокод доступен только при полной оплате картой")
        }
        if (promo.maxUsesTotal != null && promoUsageRepository.countEffectiveUses(promo.id!!) >= promo.maxUsesTotal) {
            throw BusinessRuleException("Промокод исчерпан")
        }
        if (promoUsageRepository.countEffectiveUsesByUser(promo.id!!, userId) >= promo.maxUsesPerUser) {
            throw BusinessRuleException("Вы уже использовали этот промокод")
        }
        if (servicePriceKopecks < promo.minOrderKopecks) {
            throw BusinessRuleException("Минимальная сумма заказа: ${promo.minOrderKopecks / 100} ₽")
        }
    }

    private fun invalidResult(code: String, reason: PromoValidationFailure) = PromoValidationResultDto(
        valid = false,
        code = code,
        reasonCode = reason,
    )

    private fun formatDiscountLabel(promo: PromoCode): String = when (promo.discountType) {
        DiscountType.PERCENT -> {
            val base = "${promo.discountValue}%"
            if (promo.discountCapKopecks != null) "$base (макс. ${promo.discountCapKopecks / 100} ₽)" else base
        }
        DiscountType.FIXED -> "${promo.discountValue / 100} ₽"
    }

    private fun typeLabel(type: PromoCodeType): String = when (type) {
        PromoCodeType.REFERRAL_FRIEND -> "Персональный"
        PromoCodeType.REFERRAL_REWARD -> "Персональный"
        PromoCodeType.PARTNER_PROMO -> "Партнёрский"
        PromoCodeType.MARKETING -> "Акция"
    }
}
