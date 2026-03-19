package com.qleex.bookings.recurring.dto

import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class RecurringBookingDto(
    val id: UUID,
    val clientId: UUID,
    val masterId: UUID,
    val masterName: String,
    val serviceId: UUID,
    val serviceTitle: String,
    val intervalWeeks: Int,
    val dayOfWeek: String,
    val preferredTime: String,
    val status: RecurringBookingStatus,
    val endsOn: LocalDate?,
    val nextOccurrenceDate: LocalDate,
    val cancellationReason: SeriesCancellationReason?,
    val createdAt: Instant,
) {
    companion object {
        fun from(r: RecurringBooking) = RecurringBookingDto(
            id = r.id!!,
            clientId = r.client.id!!,
            masterId = r.master.id!!,
            masterName = r.master.displayName,
            serviceId = r.service.id!!,
            serviceTitle = r.service.name,
            intervalWeeks = r.intervalWeeks,
            dayOfWeek = r.dayOfWeek.name,
            preferredTime = r.preferredTime.toString(),
            status = r.status,
            endsOn = r.endsOn,
            nextOccurrenceDate = r.nextOccurrenceDate,
            cancellationReason = r.cancellationReason,
            createdAt = r.createdAt,
        )
    }
}
