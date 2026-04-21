package com.qleex.bookings.intent.dto

import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.util.UUID

data class CreateBookingIntentDto(
    @field:NotNull val masterId: UUID,
    @field:NotNull val serviceId: UUID,
    val variantId: UUID? = null,
    // BookingIntentService additionally rejects desiredStart outside the valid window
    // (MIN_ADVANCE..MAX_ADVANCE) — the bean-validation layer catches only null/missing.
    @field:NotNull val desiredStart: Instant,
)

data class BookingIntentDto(
    val id: UUID,
)
