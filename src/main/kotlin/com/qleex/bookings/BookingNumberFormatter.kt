package com.qleex.bookings

object BookingNumberFormatter {
    fun format(num: Long): String = "Q-${num.toString().padStart(5, '0')}"
}
