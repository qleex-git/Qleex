package com.qleex.bot.dto

import com.fasterxml.jackson.annotation.JsonProperty
import com.qleex.bookings.BookingNumberFormatter
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.CancelledBy
import com.qleex.payments.enums.PaymentMode
import java.time.Instant

/**
 * Immutable снимок данных брони для асинхронных уведомлений.
 * Используется вместо JPA-entity, чтобы избежать LazyInitializationException
 * при обращении из async-потока (вне транзакции).
 */
data class BookingNotificationData(
    val masterChatId: Long?,
    val clientChatId: Long?,
    val masterId: java.util.UUID,
    val clientId: java.util.UUID,
    val masterDisplayName: String,
    val serviceName: String,
    val startsAt: Instant,
    val cancelledBy: CancelledBy? = null,
    val cancelReason: String? = null,
    @JsonProperty("lateCancellation")
    val isLateCancellation: Boolean = false,
    val masterTimezone: String = "UTC",
    val priceKopecks: Long = 0L,
    val paymentMode: PaymentMode? = null,
    val depositPercent: Int? = null,
    val bookingId: java.util.UUID? = null,
    val initiatedBy: String? = null,
    val initiatedByUserId: java.util.UUID? = null,
    val clientAlert: String? = null,
    val clientName: String? = null,
    val lastVisitNotes: String? = null,
    val bookingNumber: String? = null,
    val clientRequest: String? = null,
    /**
     * PR-19 — visit end time. Optional for backward-compat with in-flight
     * outbox events from before PR-19 (those events deserialize with
     * endsAt = null; the .ics calendar attachment in
     * [com.qleex.notifications.content.NotificationContentBuilder.buildEmail]
     * for BOOKING_CONFIRMED is skipped on null endsAt or null bookingId
     * so legacy events stay attachment-free).
     */
    val endsAt: Instant? = null,
)

/**
 * Вызывать строго ВНУТРИ @Transactional — все lazy-ассоциации
 * загружаются в открытой Hibernate-сессии.
 */
fun Booking.toNotificationData(): BookingNotificationData {
    val serviceNames = if (serviceItems.isNotEmpty()) {
        val items = serviceItems.sortedBy { it.sortOrder }
        if (items.size <= 3) {
            items.joinToString(", ") { it.serviceName }
        } else {
            items.take(2).joinToString(", ") { it.serviceName } + " +${items.size - 2} ещё"
        }
    } else {
        service.name
    }

    return BookingNotificationData(
        masterChatId       = master.user.telegramMasterChatId,
        clientChatId       = client.telegramClientChatId,
        masterId           = master.user.id!!,
        clientId           = client.id!!,
        masterDisplayName  = master.displayName,
        serviceName        = serviceNames,
        startsAt           = startsAt,
        cancelledBy        = cancelledBy,
        cancelReason       = cancelReason,
        isLateCancellation = isLateCancellation,
        masterTimezone     = master.timezone,
        priceKopecks       = servicePriceSnapshotKopecks,
        paymentMode        = paymentMode,
        depositPercent     = depositPercentSnapshot,
        bookingId          = id,
        bookingNumber      = BookingNumberFormatter.format(bookingNumber),
        clientRequest      = clientRequest,
        // PR-19 — feed Booking.endsAt forward so the email handler can
        // attach a .ics calendar invite to booking-confirmed.
        endsAt             = endsAt,
    )
}
