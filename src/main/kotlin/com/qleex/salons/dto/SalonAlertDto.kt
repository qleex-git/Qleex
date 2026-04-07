package com.qleex.salons.dto

import java.time.Instant
import java.util.UUID

enum class SalonAlertType {
    HIGH_CANCELLATION_RATE,
    ALL_MASTERS_ON_VACATION,
    NO_BOOKINGS_30D,
    OVERDUE_BOOKING,
    SALON_INACTIVE,
}

enum class SalonAlertSeverity { INFO, WARNING, CRITICAL }

data class SalonAlertDto(
    val type: SalonAlertType,
    val severity: SalonAlertSeverity,
    val message: String,
    val salonId: UUID,
    val relatedBookingIds: List<UUID> = emptyList(),
    val detectedAt: Instant,
)
