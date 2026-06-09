package com.qleex.masters

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MasterBadgeServiceTest {

    @Test
    fun `returns empty badges when no criteria met`() {
        val badges = MasterBadgeService.buildBadges(avgRating = 3.0, reviewCount = 5)
        assertTrue(badges.isEmpty())
    }

    @Test
    fun `experienced badge at 10 reviews`() {
        val badges = MasterBadgeService.buildBadges(avgRating = null, reviewCount = 10)
        assertTrue(badges.contains("experienced"))
    }

    @Test
    fun `top_rated badge at 4_5 avg rating`() {
        val badges = MasterBadgeService.buildBadges(avgRating = 4.5, reviewCount = 0)
        assertTrue(badges.contains("top_rated"))
    }

    @Test
    fun `phone_verified badge when verified`() {
        val badges = MasterBadgeService.buildBadges(avgRating = null, reviewCount = 0, hasVerifiedPhone = true)
        assertTrue(badges.contains("phone_verified"))
    }

    @Test
    fun `popular badge at threshold`() {
        val badges = MasterBadgeService.buildBadges(
            avgRating = null, reviewCount = 0,
            favoritesCount = MasterBadgeService.POPULAR_BADGE_THRESHOLD,
        )
        assertTrue(badges.contains("popular"))
    }

    @Test
    fun `no popular badge below threshold`() {
        val badges = MasterBadgeService.buildBadges(
            avgRating = null, reviewCount = 0,
            favoritesCount = MasterBadgeService.POPULAR_BADGE_THRESHOLD - 1,
        )
        assertFalse(badges.contains("popular"))
    }

    @Test
    fun `verified badge when ИНН verified`() {
        val badges = MasterBadgeService.buildBadges(avgRating = null, reviewCount = 0, innVerified = true)
        assertTrue(badges.contains("verified"))
    }

    @Test
    fun `phone-only verification does NOT add verified badge`() {
        // "verified" is document-grade (ИНН) only — phone ≠ identity.
        val badges = MasterBadgeService.buildBadges(
            avgRating = null, reviewCount = 0, hasVerifiedPhone = true, innVerified = false,
        )
        assertFalse(badges.contains("verified"))
    }

    @Test
    fun `all badges combined`() {
        val badges = MasterBadgeService.buildBadges(
            avgRating = 4.8, reviewCount = 15,
            hasVerifiedPhone = true, favoritesCount = 25, innVerified = true,
        )
        assertEquals(listOf("experienced", "top_rated", "phone_verified", "popular", "verified"), badges)
    }
}
