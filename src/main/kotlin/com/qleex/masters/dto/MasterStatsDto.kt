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
)
