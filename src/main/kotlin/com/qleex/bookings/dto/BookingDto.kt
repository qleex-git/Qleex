package com.qleex.bookings.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.enums.RescheduleBlockedReason
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.enums.PaymentStatus
import com.qleex.promo.dto.BookingPromoDto
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class BookingClientDto(
    val name: String?,
    val avatarUrl: String?,
    val completedBookings: Int,
    val noShowCount: Int,
    val recentNoShowCount: Int,
    val lateCancellationCount: Int,
    val riskLevel: String,
    val signals: List<String>,
    val actionHint: String?,
    val note: String? = null,
    val alert: String? = null,
    val tags: List<com.qleex.clientnotes.dto.TagDto> = emptyList(),
    val segment: ClientSegment? = null,
    val internalRating: Int? = null,
    val lastVisitNotes: String? = null,
    val maskedPhone: String? = null,
    val maskedEmail: String? = null,
)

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
    // Booking origin (DIRECT / SEARCH / WALK_IN / RECURRING / SALON / …). Surfaced so the
    // master calendar can badge off-platform (WALK_IN) bookings distinctly. T0.3.
    val source: BookingSource = BookingSource.DIRECT,
    val cancelledBy: CancelledBy?,
    val cancelReason: String?,
    @get:JsonProperty("lateCancellation") val isLateCancellation: Boolean,
    val paymentStatus: PaymentStatus?,
    val depositConfirmationUrl: String?,
    val paymentMode: PaymentMode,
    val createdAt: Instant,
    val master: BookingMasterDto,
    val service: BookingServiceDto,
    val cancellation: CancellationInfoDto,
    val hasReview: Boolean,
    val canReview: Boolean,
    val reviewWindowEndsAt: Instant? = null,
    val canCancel: Boolean,
    val canBookAgain: Boolean,
    val hasTip: Boolean,
    val canTip: Boolean,
    val tipWindowEndsAt: Instant?,
    val canReschedule: Boolean,
    val reschedule: RescheduleInfoDto,
    val services: List<BookingServiceItemDto> = emptyList(),
    val promo: BookingPromoDto? = null,
    val masterNote: String? = null,
    val client: BookingClientDto? = null,
    val recurringBookingId: UUID? = null,
    val autopayCompleted: Boolean = false,
    val requiresReconfirmation: Boolean = false,
    val reconfirmationIntentId: UUID? = null,
    val unreadChatCount: Int = 0,
    val chatAvailable: Boolean = false,
    val chatWritable: Boolean = false,
    val chatWritableUntil: Instant? = null,
    val clientRequest: String? = null,
    val bookingNumber: String = "",
    val hasIntakeForm: Boolean = false,
    val intakeResponseSubmitted: Boolean = false,
    val review: BookingReviewDto? = null,
    val receipt: BookingReceiptDto? = null,
    val salonMasterId: UUID? = null,
    val salonMasterName: String? = null,
    /** Non-human resource (room/chair/equipment) this booking occupies, if any (V87). */
    val salonResourceId: UUID? = null,
    val salonResourceName: String? = null,
    val salonId: UUID? = null,
    val salonName: String? = null,
    val salonOwnerName: String? = null,
    val arrivedAt: Instant? = null,
    val elapsedMinutes: Int? = null,
    @get:JsonProperty("overdue") val isOverdue: Boolean = false,
) {
    companion object {
        private const val TIP_WINDOW_DAYS = 30L

        fun from(
            b: Booking,
            paymentStatus: PaymentStatus? = null,
            depositConfirmationUrl: String? = null,
            hasReview: Boolean = false,
            canReview: Boolean = false,
            reviewWindowEndsAt: Instant? = null,
            canCancel: Boolean = false,
            canBookAgain: Boolean = false,
            cancellation: CancellationInfoDto = CancellationInfoDto(canCancelFree = false, freeUntil = null, message = ""),
            badges: List<String> = emptyList(),
            hasTip: Boolean = false,
            // Required — callers must pass Instant.now(clock). Historically defaulted to
            // Instant.now(), which made audit/read paths untestable in time-travel tests.
            now: Instant,
            canReschedule: Boolean = false,
            reschedule: RescheduleInfoDto = RescheduleInfoDto(false, null, "", null, null, 0, 2, 2),
            promo: BookingPromoDto? = null,
            client: BookingClientDto? = null,
            recurringBookingId: UUID? = null,
            autopayCompleted: Boolean = false,
            requiresReconfirmation: Boolean = false,
            reconfirmationIntentId: UUID? = null,
            masterNote: String? = null,
            services: List<BookingServiceItemDto> = emptyList(),
            unreadChatCount: Int = 0,
            chatAvailable: Boolean = false,
            chatWritable: Boolean = false,
            chatWritableUntil: Instant? = null,
            clientRequest: String? = null,
            bookingNumber: String = "",
            hasIntakeForm: Boolean = false,
            intakeResponseSubmitted: Boolean = false,
            review: BookingReviewDto? = null,
            receipt: BookingReceiptDto? = null,
            salonMasterId: UUID? = null,
            salonMasterName: String? = null,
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
            source = b.source,
            cancelledBy = b.cancelledBy,
            cancelReason = b.cancelReason,
            isLateCancellation = b.isLateCancellation,
            paymentStatus = paymentStatus,
            depositConfirmationUrl = depositConfirmationUrl,
            paymentMode = b.paymentMode,
            createdAt = b.createdAt,
            master = run {
                // Phase 5 privacy gate: expose the master's exact address
                // and accessNotes only once the booking is CONFIRMED (or
                // later). CANCELLED bookings revoke visibility even if the
                // client saw the address while the booking was active.
                val exposeExact = b.status == BookingStatus.CONFIRMED ||
                    b.status == BookingStatus.CLIENT_ARRIVED ||
                    b.status == BookingStatus.COMPLETED
                BookingMasterDto(
                    id = b.master.id!!,
                    displayName = b.master.displayName,
                    avatarUrl = b.master.avatarUrl,
                    city = b.master.city,
                    badges = badges,
                    address = if (exposeExact) b.master.address else null,
                    latitude = if (exposeExact) b.master.latitude else null,
                    longitude = if (exposeExact) b.master.longitude else null,
                    shortAddress = if (exposeExact) b.master.shortAddress else b.master.landmark ?: b.master.city,
                    landmark = b.master.landmark,
                    accessNotes = if (exposeExact) b.master.accessNotes else null,
                    precisionLevel = b.master.precisionLevel.name,
                    timezone = b.master.timezone,
                )
            },
            service = BookingServiceDto(
                id = b.service.id!!,
                title = b.service.name,
                durationMinutes = b.service.durationMinutes,
                // M4 — Long arithmetic; service price is the price-domain
                // canonical scale, used as the same Long elsewhere.
                price = b.service.priceKopecks / 100,
            ),
            cancellation = cancellation,
            hasReview = hasReview,
            canReview = canReview,
            reviewWindowEndsAt = reviewWindowEndsAt,
            canCancel = canCancel,
            canBookAgain = canBookAgain,
            hasTip = hasTip,
            canTip = b.status == BookingStatus.COMPLETED &&
                !hasTip &&
                now.isBefore(b.endsAt.plus(TIP_WINDOW_DAYS, ChronoUnit.DAYS)),
            tipWindowEndsAt = if (b.status == BookingStatus.COMPLETED) b.endsAt.plus(TIP_WINDOW_DAYS, ChronoUnit.DAYS) else null,
            canReschedule = canReschedule,
            reschedule = reschedule,
            services = services,
            promo = promo,
            masterNote = masterNote,
            client = client,
            recurringBookingId = recurringBookingId,
            autopayCompleted = autopayCompleted,
            requiresReconfirmation = requiresReconfirmation,
            reconfirmationIntentId = reconfirmationIntentId,
            unreadChatCount = unreadChatCount,
            chatAvailable = chatAvailable,
            chatWritable = chatWritable,
            chatWritableUntil = chatWritableUntil,
            clientRequest = clientRequest,
            bookingNumber = bookingNumber,
            hasIntakeForm = hasIntakeForm,
            intakeResponseSubmitted = intakeResponseSubmitted,
            review = review,
            receipt = receipt,
            salonMasterId = salonMasterId,
            salonMasterName = salonMasterName,
            salonResourceId = b.salonResource?.id,
            salonResourceName = b.salonResource?.name,
            salonId = b.salonMaster?.salon?.id,
            salonName = b.salonMaster?.salon?.name,
            salonOwnerName = b.salonMaster?.salon?.owner?.name,
            arrivedAt = b.arrivedAt,
            // Use the injected `now` (not Instant.now()) so all time-dependent fields in the
            // same DTO agree on a single reference instant — matches canTip/tipWindowEndsAt
            // above. Previously these two fields silently diverged under a fixed test clock.
            elapsedMinutes = if (b.status == com.qleex.bookings.enums.BookingStatus.CLIENT_ARRIVED && b.arrivedAt != null)
                ChronoUnit.MINUTES.between(b.arrivedAt, now).toInt().coerceAtLeast(0) else null,
            isOverdue = if (b.status == com.qleex.bookings.enums.BookingStatus.CLIENT_ARRIVED && b.arrivedAt != null) {
                val elapsed = ChronoUnit.MINUTES.between(b.arrivedAt, now)
                val planned = ChronoUnit.MINUTES.between(b.startsAt, b.endsAt)
                elapsed > planned
            } else {
                false
            },
        )
    }
}

data class BookingReceiptDto(
    val lines: List<ReceiptLineDto>,
    // M3 — Long. Receipt total = sum of line amounts. ФНС receipts for
    // high-end services (свадебный стилист, выезды) hit > 21 475 ₽ regularly;
    // truncating breaks the fiscal record's authoritative value.
    val total: Long,
    val cardType: String?,
    val cardLast4: String?,
    val paidAt: Instant?,
)

data class ReceiptLineDto(
    val label: String,
    // M3 — Long. See BookingReceiptDto.total for rationale.
    val amount: Long,
    val type: String,
)

data class BookingReviewDto(
    val id: UUID,
    val rating: Int,
    val text: String?,
    val masterReply: String?,
    val masterReplyAt: Instant?,
    val createdAt: Instant,
)

/**
 * Master-side view of a booking.
 *
 * Address-related fields (address, latitude, longitude, accessNotes) follow
 * Airbnb's "address withheld until confirmation" model:
 *
 *   * `PENDING` / `CANCELLED` / `NO_SHOW` → fields `null` (even if the master
 *     already has an exact address on their profile). Keeps the client from
 *     storing the master's home address from a request that was never
 *     accepted, and revokes visibility if the master cancels after accepting.
 *   * `CONFIRMED` / `CLIENT_ARRIVED` / `COMPLETED` → fields populated so the
 *     client can plan arrival and the master can review accessNotes.
 *
 * Salons (precisionLevel = EXACT) are always public, so the gate is
 * effectively a no-op for salon masters but it still runs — keeps the
 * contract test blunt-proof.
 *
 * Landmark fallback is always safe to ship (same as public catalog).
 */
data class BookingMasterDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val city: String?,
    val badges: List<String>,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val shortAddress: String? = null,
    val landmark: String? = null,
    val accessNotes: Map<String, Any?>? = null,
    val precisionLevel: String = "EXACT",
    // IANA tz (e.g. "Europe/Moscow") — clients render startsAt/endsAt in the master's
    // zone so admin/support staff in other regions see the correct wall-clock time.
    val timezone: String = "Europe/Moscow",
)

data class BookingServiceDto(
    val id: UUID,
    val title: String,
    val durationMinutes: Int,
    // M4 — Long. Service price is the same scale as Master profile prices —
    // high-end services blow past Int 21 475 ₽ regularly.
    val price: Long,
)

data class BookingServiceItemDto(
    val serviceId: UUID?,
    val title: String,
    val durationMinutes: Int,
    // M4 — Long, same rationale as BookingServiceDto.price above.
    val price: Long,
    val variantId: UUID? = null,
    val variantName: String? = null,
)

data class CancellationInfoDto(
    val canCancelFree: Boolean,
    val freeUntil: Instant?,
    val message: String,
)

data class RescheduleInfoDto(
    val canRescheduleFree: Boolean,
    val freeUntil: Instant?,
    val message: String,
    val reasonBlocked: RescheduleBlockedReason?,
    val reasonBlockedMessage: String?,
    val rescheduleCount: Int = 0,
    val maxReschedules: Int = 2,
    val remainingReschedules: Int = 2,
)
