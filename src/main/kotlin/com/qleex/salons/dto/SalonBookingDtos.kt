package com.qleex.salons.dto

import java.time.Instant
import java.util.UUID

data class SalonCatalogServiceDto(
    val id: UUID,
    val key: String,
    val name: String,
    val minPriceKopecks: Int,
    val maxPriceKopecks: Int,
    val minDurationMinutes: Int,
    val maxDurationMinutes: Int,
    val masterCount: Int,
)

data class SalonServiceOfferingDto(
    val salonMasterId: UUID,
    val salonMasterName: String,
    val salonMasterAvatarUrl: String?,
    val serviceId: UUID,
    val priceKopecks: Int,
    val durationMinutes: Int,
    val onVacation: Boolean,
)

data class SalonAnySlotDto(
    val startsAt: Instant,
    val endsAt: Instant,
    val salonMasterId: UUID,
    val salonMasterName: String,
    val priceKopecks: Int,
    val durationMinutes: Int,
    val reason: String? = null,
)

enum class SlotSortMode { EARLIEST, CHEAPEST, RECOMMENDED }
