package com.qleex.support.dto

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import java.time.Instant
import java.util.UUID

data class TicketBookingSummaryDto(
    val id: UUID,
    val clientName: String?,
    val masterName: String,
    val serviceTitle: String,
    val startsAt: Instant,
    val status: BookingStatus,
) {
    companion object {
        fun from(booking: Booking) = TicketBookingSummaryDto(
            id = booking.id!!,
            clientName = booking.client.name,
            masterName = booking.master.displayName,
            serviceTitle = booking.service.name,
            startsAt = booking.startsAt,
            status = booking.status,
        )
    }
}
