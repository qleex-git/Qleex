package com.qleex.bookings.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.payments.enums.PaymentStatus
import java.time.Instant
import java.util.UUID

data class BookingDto(
    val id: UUID,
    val clientId: UUID,
    val masterId: UUID,
    val masterName: String,
    val serviceId: UUID,
    val serviceTitle: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val status: BookingStatus,
    val cancelledBy: CancelledBy?,
    val cancelReason: String?,
    @get:JsonProperty("lateCancellation") val isLateCancellation: Boolean,
    val paymentStatus: PaymentStatus?,
    val depositConfirmationUrl: String?,
    val createdAt: Instant,
) {
    companion object {
        fun from(
            b: Booking,
            paymentStatus: PaymentStatus? = null,
            depositConfirmationUrl: String? = null,
        ) = BookingDto(
            id = b.id!!,
            clientId = b.client.id!!,
            masterId = b.master.id!!,
            masterName = b.master.displayName,
            serviceId = b.service.id!!,
            serviceTitle = b.service.name,
            startsAt = b.startsAt,
            endsAt = b.endsAt,
            status = b.status,
            cancelledBy = b.cancelledBy,
            cancelReason = b.cancelReason,
            isLateCancellation = b.isLateCancellation,
            paymentStatus = paymentStatus,
            depositConfirmationUrl = depositConfirmationUrl,
            createdAt = b.createdAt,
        )
    }
}
