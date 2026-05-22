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
    // M4 — Long. Slot price = master service price; same scale + rationale.
    val price: Long,
    val variantId: UUID?,
    val variantName: String?,
)
