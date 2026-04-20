package com.qleex.bookings

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

sealed interface BookingFunding {
    data class StandardPayment(val amountKopecks: Long) : BookingFunding
    data class GiftCardOnly(val giftCard: GiftCard, val amountKopecks: Long) : BookingFunding
    data class GiftCardPlusCard(val giftCard: GiftCard, val giftCardAmountKopecks: Long, val remainderKopecks: Long) : BookingFunding
    data class PackageSession(val clientPackage: ClientPackage) : BookingFunding
}

@Component
class BookingFundingResolver(
    private val giftCardRepository: GiftCardRepository,
    private val clientPackageRepository: ClientPackageRepository,
    private val clock: Clock,
) {
    /**
     * Resolve the funding path for a booking.
     * @param effectivePriceKopecks price AFTER promo discount
     * @param giftCardCode optional gift card code to apply
     * @param clientPackageId optional client package to use (pre-paid)
     * @param user the client creating the booking
     * @param masterId target master
     * @param serviceId target service
     * @param hasPromo whether a promo code was applied
     */
    @Transactional
    fun resolve(
        effectivePriceKopecks: Long,
        giftCardCode: String?,
        clientPackageId: UUID?,
        user: User,
        masterId: UUID,
        serviceId: UUID,
        hasPromo: Boolean = false,
    ): BookingFunding {
        // Mutual exclusion
        if (clientPackageId != null && giftCardCode != null)
            throw BusinessRuleException("Пакет нельзя комбинировать с сертификатом")
        if (clientPackageId != null && hasPromo)
            throw BusinessRuleException("Пакет нельзя комбинировать с промокодом")

        // Package path
        if (clientPackageId != null) {
            val cp = clientPackageRepository.findByIdForUpdate(clientPackageId)
                ?: throw NotFoundException("Пакет не найден")
            if (cp.client.id != user.id) throw NotFoundException("Пакет не найден")
            if (cp.status != ClientPackageStatus.ACTIVE)
                throw BusinessRuleException("Пакет не активен")
            if (cp.expiresAt.isBefore(Instant.now(clock)))
                throw BusinessRuleException("Пакет истёк")
            if (cp.master.id != masterId || cp.service.id != serviceId)
                throw BusinessRuleException("Пакет не подходит для этой записи")
            if (cp.sessionsRemaining <= 0)
                throw BusinessRuleException("Сессии пакета исчерпаны")
            return BookingFunding.PackageSession(cp)
        }

        // Gift card path
        if (giftCardCode != null) {
            val normalized = giftCardCode.trim().uppercase().replace(" ", "")
            val card = giftCardRepository.findByCodeForUpdate(normalized)
                ?: throw NotFoundException("Сертификат не найден")
            if (card.status !in listOf(GiftCardStatus.ACTIVE, GiftCardStatus.PARTIALLY_USED))
                throw BusinessRuleException("Сертификат недоступен")
            if (card.expiresAt.isBefore(Instant.now(clock)))
                throw BusinessRuleException("Сертификат истёк")
            card.master?.let { master ->
                if (master.id != masterId)
                    throw BusinessRuleException("Сертификат действует только у мастера ${master.displayName}")
            }
            card.redeemedBy?.let { redeemer ->
                if (redeemer.id != user.id)
                    throw BusinessRuleException("Сертификат привязан к другому аккаунту")
            }

            // Auto-link if unredeemed
            if (card.redeemedBy == null) {
                card.redeemedBy = user
                card.redeemedAt = Instant.now(clock)
            }

            val deduction = minOf(card.balanceKopecks, effectivePriceKopecks)
            if (deduction <= 0) throw BusinessRuleException("Недостаточно средств на сертификате")

            val remainder = effectivePriceKopecks - deduction
            return if (remainder == 0L) {
                BookingFunding.GiftCardOnly(card, deduction)
            } else {
                BookingFunding.GiftCardPlusCard(card, deduction, remainder)
            }
        }

        // Standard payment
        return BookingFunding.StandardPayment(effectivePriceKopecks)
    }
}
