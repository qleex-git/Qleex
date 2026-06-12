package com.qleex.bookings.dto

import com.qleex.bookings.enums.BookingSource
import com.qleex.bookings.recurring.dto.RecurringBookingOptions
import com.qleex.payments.enums.PaymentMode
import jakarta.validation.constraints.Future
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class CreateBookingDto(
    @field:NotNull val masterId: UUID,
    @field:NotNull val serviceId: UUID,
    @field:NotNull @field:Future val startsAt: Instant,
    val savedPaymentMethodId: UUID? = null,
    val savePaymentMethod: Boolean? = null,
    val deviceId: String? = null,
    val paymentMode: PaymentMode? = null,
    val promoCode: String? = null,
    val recurring: RecurringBookingOptions? = null,
    val additionalServiceIds: List<UUID>? = null,
    val variantId: UUID? = null,
    val additionalVariantIds: List<UUID?>? = null,
    @field:Size(max = 500) val clientRequest: String? = null,
    val giftCardCode: String? = null,
    val clientPackageId: UUID? = null,
    val salonMasterId: UUID? = null,
    /** Channel attribution; FE passes SEARCH/FAVORITE/REBOOK/etc. Defaults DIRECT when absent. */
    val source: BookingSource? = null,
)
