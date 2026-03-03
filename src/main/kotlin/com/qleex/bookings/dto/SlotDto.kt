package com.qleex.bookings.dto

import java.time.Instant

data class SlotDto(
    val startsAt: Instant,
    val endsAt: Instant,
)
