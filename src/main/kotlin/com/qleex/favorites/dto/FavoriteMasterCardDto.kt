package com.qleex.favorites.dto

import com.qleex.masters.dto.MasterProfileSummaryDto
import java.time.Instant
import java.util.UUID

data class FavoriteMasterCardDto(
    val master: MasterProfileSummaryDto,
    val lastBookedServiceTitle: String?,
    val lastBookedServiceId: UUID?,
    val lastBookedAt: Instant?,
    val completedBookingsCount: Int,
    val canBookAgain: Boolean,
    val favoritedAt: Instant,
)
