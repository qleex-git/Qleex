package com.qleex.masters

object MasterBadgeService {
    const val POPULAR_BADGE_THRESHOLD = 20

    fun buildBadges(
        avgRating: Double?,
        reviewCount: Long,
        hasVerifiedPhone: Boolean = false,
        favoritesCount: Int = 0,
    ): List<String> = buildList {
        if (reviewCount >= 10) add("experienced")
        if (avgRating != null && avgRating >= 4.5) add("top_rated")
        if (hasVerifiedPhone) add("phone_verified")
        if (favoritesCount >= POPULAR_BADGE_THRESHOLD) add("popular")
    }
}
