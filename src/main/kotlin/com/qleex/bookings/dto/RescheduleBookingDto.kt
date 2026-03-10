package com.qleex.bookings.dto

import jakarta.validation.constraints.Future
import jakarta.validation.constraints.NotNull
import java.time.Instant

data class RescheduleBookingDto(
    @field:NotNull @field:Future val startsAt: Instant,
)

data class RescheduleResultDto(
    val newBooking: BookingDto,
    val paymentAction: ReschedulePaymentAction,
    val depositMessage: String,
    val refundExpected: Boolean,
    val requiresNewDeposit: Boolean,
)

enum class ReschedulePaymentAction {
    NONE,
    REFUNDED_AND_RECHARGED,
    RETAINED_AND_RECHARGED,
}
