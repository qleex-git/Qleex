package com.qleex.giftcards

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.giftcards.dto.GiftCardCheckResultDto
import com.qleex.giftcards.dto.GiftCardDto
import com.qleex.giftcards.dto.PurchaseGiftCardDto
import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import com.qleex.giftcards.repository.GiftCardUsageRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class GiftCardService(
    private val giftCardRepository: GiftCardRepository,
    private val giftCardUsageRepository: GiftCardUsageRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val clock: Clock,
) {
    companion object {
        private val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray()
        private val secureRandom = SecureRandom()
    }

    @Transactional
    fun purchase(user: User, dto: PurchaseGiftCardDto): GiftCardDto {
        val master = dto.masterId?.let {
            masterProfileRepository.findById(it).orElseThrow { NotFoundException("Мастер не найден") }
        }
        val now = Instant.now(clock)
        val code = generateCode()
        val card = giftCardRepository.save(
            GiftCard(
                code = code,
                purchaser = user,
                amountKopecks = dto.amount * 100L,
                balanceKopecks = dto.amount * 100L,
                status = GiftCardStatus.ACTIVE,
                recipientEmail = dto.recipientEmail,
                recipientPhone = dto.recipientPhone,
                recipientName = dto.recipientName,
                message = dto.message,
                master = master,
                purchasedAt = now,
                activatedAt = now,
                expiresAt = now.plus(Duration.ofDays(365)),
            ),
        )
        return GiftCardDto.from(card)
    }

    fun check(code: String): GiftCardCheckResultDto {
        val normalized = normalizeCode(code)
        val card = giftCardRepository.findByCode(normalized)
            ?: throw NotFoundException("Сертификат не найден")
        return GiftCardCheckResultDto(
            // M1 — Long throughout, no Int downcast.
            balance = card.balanceKopecks / 100,
            status = card.status,
            expiresAt = card.expiresAt,
            masterName = card.master?.displayName,
            isRedeemed = card.redeemedBy != null,
        )
    }

    @Transactional
    fun redeem(user: User, code: String): GiftCardDto {
        val normalized = normalizeCode(code)
        val card = giftCardRepository.findByCodeForUpdate(normalized)
            ?: throw NotFoundException("Сертификат не найден")
        if (card.status !in listOf(GiftCardStatus.ACTIVE, GiftCardStatus.PARTIALLY_USED))
            throw BusinessRuleException("Сертификат недоступен")
        if (card.expiresAt.isBefore(Instant.now(clock)))
            throw BusinessRuleException("Сертификат истёк")
        val existingRedeemer = card.redeemedBy
        if (existingRedeemer != null && existingRedeemer.id != user.id)
            throw BusinessRuleException("Сертификат уже привязан к другому аккаунту")
        if (card.redeemedBy == null) {
            card.redeemedBy = user
            card.redeemedAt = Instant.now(clock)
            giftCardRepository.save(card)
        }
        return GiftCardDto.from(card)
    }

    /**
     * Deduct balance from a gift card for a booking.
     * The caller (BookingFundingResolver) is responsible for creating the GiftCardUsage row.
     * Returns the actual deducted amount in kopecks.
     */
    @Transactional
    fun reserveBalance(giftCardId: UUID, amountKopecks: Long, masterId: UUID): Long {
        val card = giftCardRepository.findByIdForUpdate(giftCardId)
            ?: throw NotFoundException("Подарочный сертификат не найден")
        validateCardForUse(card, masterId)
        val deductAmount = minOf(card.balanceKopecks, amountKopecks)
        if (deductAmount <= 0) throw BusinessRuleException("Недостаточно средств на сертификате")
        card.balanceKopecks -= deductAmount
        card.status = if (card.balanceKopecks == 0L) GiftCardStatus.FULLY_USED else GiftCardStatus.PARTIALLY_USED
        giftCardRepository.save(card)
        return deductAmount
    }

    /**
     * Restore balance to a gift card (e.g. on booking cancellation).
     * The caller is responsible for deleting the GiftCardUsage row.
     */
    @Transactional
    fun restoreBalance(giftCardId: UUID, amountKopecks: Long) {
        val card = giftCardRepository.findByIdForUpdate(giftCardId) ?: return
        card.balanceKopecks = minOf(card.balanceKopecks + amountKopecks, card.amountKopecks)
        // A terminal card (EXPIRED or CANCELLED/voided) must stay terminal even when balance is
        // restored on cancellation — otherwise the when below would flip it back to ACTIVE /
        // PARTIALLY_USED and a dead card becomes reusable. FULLY_USED is intentionally NOT terminal
        // here: restoring balance legitimately reopens it to PARTIALLY_USED.
        if (card.status != GiftCardStatus.EXPIRED && card.status != GiftCardStatus.CANCELLED) {
            card.status = when {
                card.balanceKopecks == card.amountKopecks -> GiftCardStatus.ACTIVE
                card.balanceKopecks > 0 -> GiftCardStatus.PARTIALLY_USED
                else -> card.status
            }
        }
        giftCardRepository.save(card)
    }

    /**
     * Expire all gift cards whose expiresAt has passed and status is ACTIVE or PARTIALLY_USED.
     * @return the number of cards expired
     */
    @Transactional
    fun expireCards(): Int {
        val expired = giftCardRepository.findExpired(
            listOf(GiftCardStatus.ACTIVE, GiftCardStatus.PARTIALLY_USED),
            Instant.now(clock),
        )
        if (expired.isEmpty()) return 0
        expired.forEach { it.status = GiftCardStatus.EXPIRED }
        giftCardRepository.saveAll(expired)
        return expired.size
    }

    fun myPurchased(user: User): List<GiftCardDto> =
        giftCardRepository.findByPurchaserIdOrderByCreatedAtDesc(user.id!!).map { GiftCardDto.from(it) }

    fun myReceived(user: User): List<GiftCardDto> =
        giftCardRepository.findByRedeemedByIdOrderByRedeemedAtDesc(user.id!!).map { GiftCardDto.from(it) }

    private fun validateCardForUse(card: GiftCard, masterId: UUID) {
        if (card.status !in listOf(GiftCardStatus.ACTIVE, GiftCardStatus.PARTIALLY_USED))
            throw BusinessRuleException("Сертификат недоступен")
        if (card.expiresAt.isBefore(Instant.now(clock)))
            throw BusinessRuleException("Сертификат истёк")
        val cardMaster = card.master
        if (cardMaster != null && cardMaster.id != masterId)
            throw BusinessRuleException("Сертификат действует только у мастера ${cardMaster.displayName}")
    }

    private fun generateCode(): String {
        repeat(10) {
            val p1 = randomBlock(4)
            val p2 = randomBlock(4)
            val code = "QLEEX-$p1-$p2"
            if (giftCardRepository.findByCode(code) == null) return code
        }
        throw BusinessRuleException("Не удалось сгенерировать уникальный код сертификата")
    }

    private fun randomBlock(len: Int): String =
        (1..len).map { CODE_CHARS[secureRandom.nextInt(CODE_CHARS.size)] }.joinToString("")

    internal fun normalizeCode(raw: String): String =
        raw.trim().uppercase().replace(" ", "").let {
            if (!it.contains("-") && it.length == 13 && it.startsWith("QLEEX"))
                "QLEEX-${it.substring(5, 9)}-${it.substring(9)}"
            else it
        }
}
