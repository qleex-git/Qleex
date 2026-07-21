package com.qleex.referral.dto

import com.qleex.referral.enums.ReferralStatus
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant

/** `POST /api/v1/app/referrals/claim`. */
data class ClaimReferralRequestDto(
    @field:NotBlank
    @field:Size(min = 3, max = 32)
    val code: String,
)

data class ClaimReferralResultDto(
    val status: ReferralStatus,
    val friendDiscountLabel: String,
    /**
     * Честность интерфейса: скидка не может быть потрачена, пока
     * `app.payments.enabled=false`. Фронт обязан сказать это прямо, а не
     * показывать «−X%», которое сегодня не сработает.
     */
    val spendable: Boolean,
)

data class ReferralRewardDto(
    val code: String,
    val discountLabel: String,
    val validUntil: Instant?,
    val spendable: Boolean,
)

/** `GET /api/v1/app/referrals/me`. */
data class MyReferralDto(
    val code: String,
    val shareUrl: String,
    val invitedCount: Int,
    val qualifiedCount: Int,
    val rewardedCount: Int,
    val friendDiscountLabel: String,
    val rewardDiscountLabel: String,
    val rewardsSpendable: Boolean,
    val rewards: List<ReferralRewardDto>,
)
