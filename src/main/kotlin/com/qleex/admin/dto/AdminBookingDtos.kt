package com.qleex.admin.dto

import com.qleex.bookings.dto.BookingDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.payments.enums.PaymentMode
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.util.UUID

data class AdminActionDto(
    @field:NotBlank(message = "Reason is required")
    @field:Size(min = 5, max = 500)
    val reason: String,
)

data class AdminBookingActionResult(
    val booking: BookingDto,
    val oldStatus: String,
    val newStatus: String,
    val action: String,
    val changed: Boolean,
    val paymentOutcome: String?,
    val promoOutcome: String?,
)

data class AdminBookingDetailDto(
    val booking: BookingDto,
    val paymentStatus: String?,
    val paymentMode: String,
    val promoCode: String?,
    val discountAmountKopecks: Int,
    val rescheduleCount: Int,
    val cancelledBy: String?,
    val isLateCancellation: Boolean,
)
