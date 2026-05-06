package com.qleex.masters.dto

import java.math.BigDecimal
import java.time.Instant

/**
 * Master's view of their own fee state. Surfaced via GET /api/v1/app/masters/me/fee-status.
 * Never embedded in the public MasterProfileDto — fee data must not leak through the catalog.
 *
 * @property platformFeePercent  the *post-promo* rate; what the master will pay once the
 *                               promotion expires (typically 5.00, can be 0.00 for Founding tier).
 * @property feePromotionEndsAt  the deadline of the active 0% promotion. NULL means no
 *                               promotion (either Founding lifetime, where platformFeePercent
 *                               is also 0, or the promo has been cleared / never granted).
 * @property effectivePercent    what the master is actually charged today. 0 while promo
 *                               active, otherwise [platformFeePercent].
 * @property daysRemaining       full days left in the active promotion, ceil-rounded so
 *                               the last active day still reads as ≥ 1 (a master with
 *                               12 hours left sees "1 день" rather than "0"). NULL when
 *                               there is no active promotion.
 */
data class FeeStatusDto(
    val platformFeePercent: BigDecimal,
    val feePromotionEndsAt: Instant?,
    val effectivePercent: BigDecimal,
    val daysRemaining: Long?,
)
