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
    val master: BookingMasterDto,
    val service: BookingServiceDto,
    val cancellation: CancellationInfoDto,
    val hasReview: Boolean,
    val canReview: Boolean,
    val canCancel: Boolean,
    val canBookAgain: Boolean,
) {
    companion object {
        fun from(
            b: Booking,
            paymentStatus: PaymentStatus? = null,
            depositConfirmationUrl: String? = null,
            hasReview: Boolean = false,
            canReview: Boolean = false,
            canCancel: Boolean = false,
            canBookAgain: Boolean = false,
            cancellation: CancellationInfoDto = CancellationInfoDto(canCancelFree = false, freeUntil = null, message = ""),
            badges: List<String> = emptyList(),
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
            master = BookingMasterDto(
                id = b.master.id!!,
                displayName = b.master.displayName,
                avatarUrl = b.master.avatarUrl,
                city = b.master.city,
                badges = badges,
            ),
            service = BookingServiceDto(
                id = b.service.id!!,
                title = b.service.name,
                durationMinutes = b.service.durationMinutes,
                price = b.service.priceKopecks / 100,
            ),
            cancellation = cancellation,
            hasReview = hasReview,
            canReview = canReview,
            canCancel = canCancel,
            canBookAgain = canBookAgain,
        )
    }
}

data class BookingMasterDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val city: String?,
    val badges: List<String>,
)

data class BookingServiceDto(
    val id: UUID,
    val title: String,
    val durationMinutes: Int,
    val price: Int,
)

data class CancellationInfoDto(
    val canCancelFree: Boolean,
    val freeUntil: Instant?,
    val message: String,
)
