package com.qleex.masters.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min

/**
 * Request body for the targeted daily-cap update (PUT /app/masters/me/max-bookings-per-day).
 * `0` = "no limit" (stored as NULL); `1..50` = the cap. Mirrors [SetBufferDto].
 */
data class SetMaxBookingsPerDayDto(
    @field:Min(0) @field:Max(50)
    val maxBookingsPerDay: Int,
)
