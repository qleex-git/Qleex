package com.qleex.masters

object MasterBadgeService {
    const val POPULAR_BADGE_THRESHOLD = 20

    // Behavioral-badge thresholds (master-facing, on the Продвижение hub).
    const val FREQUENTLY_BOOKED_30D_THRESHOLD = 8
    const val TOP_OF_WEEK_MAX_RANK = 3

    fun buildBadges(
        avgRating: Double?,
        reviewCount: Long,
        hasVerifiedPhone: Boolean = false,
        favoritesCount: Int = 0,
        innVerified: Boolean = false,
    ): List<String> = buildList {
        if (reviewCount >= 10) add("experienced")
        if (avgRating != null && avgRating >= 4.5) add("top_rated")
        if (hasVerifiedPhone) add("phone_verified")
        if (favoritesCount >= POPULAR_BADGE_THRESHOLD) add("popular")
        // "Проверенный" = ИНН подтверждён (document-grade). Phone-only verification
        // is intentionally NOT surfaced as "verified" — phone ≠ identity.
        if (innVerified) add("verified")
    }

    /**
     * Behavioral (earned-by-activity) badges, distinct from the verification/hygiene badges above.
     * Computed from data the master already has — no new schema:
     * - `responds_fast` — every active service auto-confirms, so bookings are accepted instantly.
     * - `frequently_booked` — trailing-30d COMPLETED visits ≥ threshold (denormalized counter).
     * - `top_of_week` — ranked within the top [TOP_OF_WEEK_MAX_RANK] by new bookings this week.
     */
    fun buildBehavioralBadges(
        allActiveServicesAutoConfirm: Boolean,
        bookings30dCount: Int,
        isTopOfWeek: Boolean,
    ): List<String> = buildList {
        if (allActiveServicesAutoConfirm) add("responds_fast")
        if (bookings30dCount >= FREQUENTLY_BOOKED_30D_THRESHOLD) add("frequently_booked")
        if (isTopOfWeek) add("top_of_week")
    }
}
