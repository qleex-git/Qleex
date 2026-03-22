package com.qleex.bookings.dto

import java.time.Instant
import java.util.UUID

data class AnyMasterSlotDto(
    val startsAt: Instant,
    val endsAt: Instant,
    val masterId: UUID,
    val masterName: String,
    val masterSlug: String?,
    val masterAvatarUrl: String?,
    val masterRating: Double?,
    val serviceId: UUID,
    val serviceTitle: String,
    val price: Int,
    val variantId: UUID?,
    val variantName: String?,
)
