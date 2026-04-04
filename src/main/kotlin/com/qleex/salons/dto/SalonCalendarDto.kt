package com.qleex.salons.dto

import com.qleex.bookings.dto.BookingDto
import java.util.UUID

data class SalonCalendarColumnDto(
    val salonMasterId: UUID?,
    val displayName: String,
    val avatarUrl: String?,
    val isUnassigned: Boolean,
    val schedule: List<SalonMasterScheduleDto>,
    val bookingCount: Int,
    val bookings: List<BookingDto>,
)

data class SalonCalendarDto(
    val columns: List<SalonCalendarColumnDto>,
    val totalBookings: Int,
    val unassignedCount: Int,
)
