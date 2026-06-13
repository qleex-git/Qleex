package com.qleex.masters.dto

data class MasterStatsDto(
    val totalBookings: Long,
    val completedBookings: Long,
    val cancelledByClient: Long,
    val cancelledByMaster: Long,
    val noShowCount: Long,
    val averageRating: Double?,
    val reviewCount: Long,
    val completionRate: Int?,
    val memberSinceDays: Long,
    val profileCompleteness: Int,
    val favoritesCount: Int,
    // Bookings attributed to a link the master personally shared (`/m/{slug}?source=shared`).
    // Powers the "N записей с вашей ссылки" growth-loop card on the Продвижение hub.
    val sharedBookings: Long = 0,
    // Trailing-7-day deltas — the dynamic ("+N за неделю") that beats static totals on the strip.
    val bookingsLast7d: Long = 0,
    val reviewsLast7d: Long = 0,
    // Behavioral badges (responds_fast / frequently_booked / top_of_week) — see MasterBadgeService.
    val behavioralBadges: List<String> = emptyList(),
)
