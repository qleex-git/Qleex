package com.qleex.bookings.intent.dto

import java.time.Instant
import java.util.UUID

data class CreateBookingIntentDto(
    val masterId: UUID,
    val serviceId: UUID,
    val variantId: UUID? = null,
    val desiredStart: Instant,
)

data class BookingIntentDto(
    val id: UUID,
)
