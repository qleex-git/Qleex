package com.qleex.bookings.recurring.dto

import jakarta.validation.constraints.NotNull
import java.time.LocalDate

data class RecurringBookingOptions(
    @field:NotNull val intervalWeeks: Int,
    val endsOn: LocalDate? = null,
)
