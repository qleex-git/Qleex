package com.qleex.referral

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.promo.entity.PromoCode
import com.qleex.promo.enums.DiscountType
import com.qleex.promo.enums.PromoCodeStatus
import com.qleex.promo.enums.PromoCodeType
import com.qleex.promo.repository.PromoCodeRepository
import com.qleex.referral.dto.ClaimReferralResultDto
import com.qleex.referral.dto.MyReferralDto
import com.qleex.referral.dto.ReferralRewardDto
import com.qleex.referral.entity.Referral
import com.qleex.referral.enums.ReferralStatus
import com.qleex.referral.repository.ReferralRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Реферальная программа. Скидочная механика ПЕРЕИСПОЛЬЗУЕТ модуль `promo`:
 * приглашение — обычный `REFERRAL_FRIEND` промокод с `owner_user_id` = реферер,
 * награда — `REFERRAL_REWARD` с тем же владельцем. Никакого параллельного
 * дисконт-движка; все существующие гейты (`FULL_CARD_REQUIRED`,
 * `SELF_USE_NOT_ALLOWED`, лимиты использований) продолжают действовать как есть.
 *
 * Атрибуция сделана отдельным claim-эндпоинтом, а не правкой пяти auth-флоу:
 * фронт запоминает `?ref=CODE` и зовёт `claim` после первого успешного входа.
 * «Приглашённый реально новый» проверяется по `user.createdAt` внутри
 * [ReferralProperties.claimWindowHours] плюс «ноль завершённых записей».
 */
@Service
class ReferralService(
    private val referralRepository: ReferralRepository,
    private val promoCodeRepository: PromoCodeRepository,
    private val bookingRepository: BookingRepository,
    private val paymentsFeatureFlag: PaymentsFeatureFlag,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val appUrls: AppUrlProperties,
    private val properties: ReferralProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val random = SecureRandom()

    // ── read ──────────────────────────────────────────────────────────────

    /**
     * Персональный `REFERRAL_FRIEND` создаётся ЛЕНИВО при первом обращении —
     * не при регистрации, иначе каждый зарегистрировавшийся навсегда получает
     * строку в `promo_codes`, которой никогда не воспользуется.
     */
    @Transactional
    fun myReferral(user: User): MyReferralDto {
        requireEnabled()
        val userId = requireNotNull(user.id) { "User must be persisted" }

        val invite = findOrCreateInviteCode(user, userId)
        val referrals = referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(userId)
        val spendable = paymentsFeatureFlag.isEnabled

        return MyReferralDto(
            code = invite.code,
            shareUrl = appUrls.clientUrl("/?ref=${invite.code}"),
            invitedCount = referrals.size,
            // QUALIFIED и REWARDED оба означают «друг дошёл до завершённой записи».
            qualifiedCount = referrals.count { it.status == ReferralStatus.QUALIFIED || it.status == ReferralStatus.REWARDED },
            rewardedCount = referrals.count { it.status == ReferralStatus.REWARDED },
            friendDiscountLabel = "${properties.friendDiscountPercent}%",
            rewardDiscountLabel = "${properties.rewardDiscountPercent}%",
            rewardsSpendable = spendable,
            rewards = referrals.mapNotNull { it.rewardPromoCode }.map {
                ReferralRewardDto(
                    code = it.code,
                    discountLabel = discountLabel(it),
                    validUntil = it.validUntil,
                    spendable = spendable,
                )
            },
        )
    }

    // ── claim ─────────────────────────────────────────────────────────────

    @Transactional
    fun claim(user: User, code: String): ClaimReferralResultDto {
        requireEnabled()
        val userId = requireNotNull(user.id) { "User must be persisted" }
        val normalized = code.uppercase().trim()

        if (!CODE_PATTERN.matches(normalized)) {
            throw BusinessRuleException("Реферальный код не найден", ErrorCode.REFERRAL_CODE_INVALID)
        }
        if (referralRepository.findByInviteeId(userId) != null) {
            throw BusinessRuleException("Реферальный код уже применён", ErrorCode.REFERRAL_ALREADY_CLAIMED)
        }

        val now = Instant.now(clock)
        if (user.createdAt.isBefore(now.minus(properties.claimWindowHours, ChronoUnit.HOURS))) {
            throw BusinessRuleException(
                "Реферальный код действует только для новых аккаунтов",
                ErrorCode.REFERRAL_WINDOW_EXPIRED,
            )
        }
        // Любая НЕ отменённая запись, а не только завершённая: атрибуция обязана быть
        // причинной. Код, применённый поверх уже созданной записи, эту запись не вызвал —
        // иначе реферер получал бы награду за визит, к которому не имеет отношения.
        if (bookingRepository.countByClientIdAndStatusNot(userId, BookingStatus.CANCELLED) > 0) {
            throw BusinessRuleException(
                "Реферальный код доступен только до первой записи",
                ErrorCode.REFERRAL_NOT_ELIGIBLE,
            )
        }

        val invite = promoCodeRepository.findByCode(normalized)
        if (invite == null || invite.type != PromoCodeType.REFERRAL_FRIEND || invite.status != PromoCodeStatus.ACTIVE) {
            throw BusinessRuleException("Реферальный код не найден", ErrorCode.REFERRAL_CODE_INVALID)
        }
        val referrer = invite.owner
            ?: throw BusinessRuleException("Реферальный код не найден", ErrorCode.REFERRAL_CODE_INVALID)
        if (referrer.id == userId) {
            // Отдельный от PromoCodeService.SELF_USE_NOT_ALLOWED момент жизненного
            // цикла: там самоиспользование ловится при бронировании, здесь — до
            // создания самой связи.
            throw BusinessRuleException("Нельзя пригласить самого себя", ErrorCode.REFERRAL_SELF_CLAIM)
        }

        val referral = Referral(
            referrer = referrer,
            invitee = user,
            invitePromoCode = invite,
            status = ReferralStatus.ATTRIBUTED,
            attributedAt = now,
            createdAt = now,
            updatedAt = now,
        )
        try {
            // saveAndFlush, а НЕ save: id генерируется приложением (GenerationType.UUID),
            // поэтому persist() не заставляет Hibernate сходить в БД, INSERT откладывается
            // до авто-flush на коммите — то есть УЖЕ ПОСЛЕ выхода из метода, и этот catch
            // никогда бы не сработал. Проигравший гонку получал бы 500 вместо 409.
            referralRepository.saveAndFlush(referral)
        } catch (e: DataIntegrityViolationException) {
            // Гонку двух параллельных claim закрывает uq_referrals_invitee.
            // Проигравший должен получить доменную ошибку, а не 500.
            log.info("Referral claim lost the race for invitee {} — unique constraint held", userId, e)
            throw BusinessRuleException("Реферальный код уже применён", ErrorCode.REFERRAL_ALREADY_CLAIMED)
        }

        auditService.log(
            "REFERRAL_ATTRIBUTED", userId, "REFERRAL", referral.id?.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "referrerUserId" to referrer.id,
                    "inviteePromoCodeId" to invite.id,
                    "code" to invite.code,
                ),
            ),
        )

        return ClaimReferralResultDto(
            status = ReferralStatus.ATTRIBUTED,
            friendDiscountLabel = "${properties.friendDiscountPercent}%",
            spendable = paymentsFeatureFlag.isEnabled,
        )
    }

    // ── reward ────────────────────────────────────────────────────────────

    /**
     * Вызывается из [ReferralRewardHandler] по outbox-событию завершения записи.
     *
     * Идемпотентность держится на статусе: продвигается ТОЛЬКО [ReferralStatus.ATTRIBUTED],
     * поэтому вторая (и любая последующая) завершённая запись приглашённого —
     * и повторная доставка того же события — не выпускают вторую награду.
     */
    @Transactional
    fun onBookingCompleted(bookingId: UUID) {
        if (!properties.enabled) return

        val booking = bookingRepository.findById(bookingId).orElse(null) ?: return
        // Защита от гонки со статусом: наградa положена только за реально
        // завершённую запись (отмена / NO_SHOW не квалифицируют).
        if (booking.status != BookingStatus.COMPLETED) return

        val inviteeId = booking.client.id ?: return
        val referral = referralRepository.findByInviteeId(inviteeId) ?: return
        if (referral.status != ReferralStatus.ATTRIBUTED) return

        val now = Instant.now(clock)
        referral.status = ReferralStatus.QUALIFIED
        referral.qualifiedAt = now
        referral.qualifyingBooking = booking
        referral.updatedAt = now

        // Payout-side anti-fraud. Attribution is guarded elsewhere; without this, a
        // referrer can mint throwaway accounts, push one cheap completed booking through
        // each and harvest a reward per account. Rejecting (rather than dropping the
        // event) is deliberate: REJECTED is terminal, so the same invitee is not
        // re-evaluated on every subsequent completed booking.
        val rejection = rewardRejectionReason(referral, now, booking.servicePriceSnapshotKopecks)
        if (rejection != null) {
            referral.status = ReferralStatus.REJECTED
            referral.updatedAt = now
            referralRepository.save(referral)
            auditService.log(
                "REFERRAL_REWARD_REJECTED", referral.referrer.id, "REFERRAL", referral.id?.toString(),
                objectMapper.writeValueAsString(
                    mapOf("clientId" to inviteeId, "bookingId" to bookingId, "reason" to rejection),
                ),
            )
            return
        }

        auditService.log(
            "REFERRAL_QUALIFIED", referral.referrer.id, "REFERRAL", referral.id?.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "clientId" to inviteeId,
                    "bookingId" to bookingId,
                ),
            ),
        )

        val reward = promoCodeRepository.save(
            PromoCode(
                code = generateUniqueCode(),
                type = PromoCodeType.REFERRAL_REWARD,
                discountType = DiscountType.PERCENT,
                discountValue = properties.rewardDiscountPercent.toLong(),
                discountCapKopecks = properties.rewardCapKopecks,
                minOrderKopecks = properties.minOrderKopecks,
                maxUsesTotal = 1,
                maxUsesPerUser = 1,
                status = PromoCodeStatus.ACTIVE,
                owner = referral.referrer,
                validFrom = now,
                validUntil = now.plus(properties.rewardValidDays, ChronoUnit.DAYS),
                description = "Награда за приглашённого друга",
                createdAt = now,
                updatedAt = now,
            ),
        )

        referral.rewardPromoCode = reward
        referral.status = ReferralStatus.REWARDED
        referral.rewardedAt = now
        referral.updatedAt = now
        referralRepository.save(referral)

        auditService.log(
            "REFERRAL_REWARDED", referral.referrer.id, "REFERRAL", referral.id?.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "clientId" to inviteeId,
                    "bookingId" to bookingId,
                    "code" to reward.code,
                    "discountPercent" to properties.rewardDiscountPercent,
                    "validUntil" to reward.validUntil,
                ),
            ),
        )
    }

    // ── internals ─────────────────────────────────────────────────────────

    /**
     * Why a reward must NOT be minted, or `null` when it may. Returns a stable machine
     * reason so the audit trail says which control fired.
     */
    private fun rewardRejectionReason(referral: Referral, now: Instant, qualifyingPriceKopecks: Long): String? {
        // A suspended/banned/deleted referrer is not paid — the account is exactly the
        // one a fraud review would have frozen.
        if (referral.referrer.status != UserStatus.ACTIVE) return "REFERRER_NOT_ACTIVE"

        // Settlement happens off-platform, so "completed" is cheap to manufacture: a
        // token-priced service marked done would otherwise mint a percentage discount.
        if (qualifyingPriceKopecks < properties.minQualifyingOrderKopecks) return "QUALIFYING_ORDER_TOO_SMALL"

        val referrerId = referral.referrer.id ?: return "REFERRER_UNKNOWN"

        if (referralRepository.countRewardedByReferrer(referrerId) >= properties.maxRewardsPerReferrer) {
            return "LIFETIME_CAP"
        }
        val since = now.minus(properties.rewardWindowDays, ChronoUnit.DAYS)
        if (referralRepository.countRewardedByReferrerSince(referrerId, since) >= properties.maxRewardsPerWindow) {
            return "WINDOW_CAP"
        }
        return null
    }

    private fun requireEnabled() {
        if (!properties.enabled) {
            throw BusinessRuleException("Реферальная программа недоступна", ErrorCode.REFERRAL_DISABLED)
        }
    }

    private fun findOrCreateInviteCode(user: User, userId: UUID): PromoCode {
        promoCodeRepository.findFirstByOwnerIdAndTypeAndStatus(
            userId, PromoCodeType.REFERRAL_FRIEND, PromoCodeStatus.ACTIVE,
        )?.let { return it }

        val now = Instant.now(clock)
        val promo = PromoCode(
            code = generateUniqueCode(),
            type = PromoCodeType.REFERRAL_FRIEND,
            discountType = DiscountType.PERCENT,
            discountValue = properties.friendDiscountPercent.toLong(),
            minOrderKopecks = properties.minOrderKopecks,
            maxUsesPerUser = 1,
            status = PromoCodeStatus.ACTIVE,
            owner = user,
            validFrom = now,
            description = "Персональный код приглашения",
            createdAt = now,
            updatedAt = now,
        )
        return try {
            // saveAndFlush по той же причине, что и в claim(): без явного flush нарушение
            // uq_promo_referral_friend_owner всплыло бы только на коммите, мимо этого catch.
            promoCodeRepository.saveAndFlush(promo)
        } catch (e: DataIntegrityViolationException) {
            // uq_promo_referral_friend_owner — два параллельных GET /me.
            log.info("Concurrent invite-code creation for user {} — reusing the winner", userId, e)
            promoCodeRepository.findFirstByOwnerIdAndTypeAndStatus(
                userId, PromoCodeType.REFERRAL_FRIEND, PromoCodeStatus.ACTIVE,
            ) ?: throw e
        }
    }

    /**
     * Сегмент из безошибочного алфавита (без `0/O/1/I/L`), формат обязан
     * удовлетворять существующему DB-CHECK `^[A-Z0-9_-]{3,32}$`.
     */
    private fun generateUniqueCode(): String {
        repeat(CODE_ATTEMPTS) {
            val candidate = (1..CODE_LENGTH)
                .map { ALPHABET[random.nextInt(ALPHABET.length)] }
                .joinToString("")
            if (promoCodeRepository.findByCode(candidate) == null) return candidate
        }
        throw IllegalStateException("Не удалось сгенерировать уникальный реферальный код за $CODE_ATTEMPTS попыток")
    }

    private fun discountLabel(promo: PromoCode): String = when (promo.discountType) {
        DiscountType.PERCENT -> {
            val base = "${promo.discountValue}%"
            if (promo.discountCapKopecks != null) "$base (макс. ${promo.discountCapKopecks / 100} ₽)" else base
        }
        DiscountType.FIXED -> "${promo.discountValue / 100} ₽"
    }

    private companion object {
        val CODE_PATTERN = Regex("^[A-Z0-9_-]{3,32}$")

        /** Без `0 O 1 I L` — код читают вслух и переписывают с экрана. */
        const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        const val CODE_LENGTH = 8
        const val CODE_ATTEMPTS = 10
    }
}
