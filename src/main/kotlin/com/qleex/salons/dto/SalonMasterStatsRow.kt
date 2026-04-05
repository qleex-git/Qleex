package com.qleex.salons.dto

import java.util.UUID

data class SalonMasterStatsRow(
    val salonMasterId: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val totalBookings: Long,
    val completedBookings: Long,
    val completionRate: Double?,
    val gmvKopecks: Long,
    val avgRating: Double?,
    val reviewCount: Long,
    val uniqueClients: Long,
)
