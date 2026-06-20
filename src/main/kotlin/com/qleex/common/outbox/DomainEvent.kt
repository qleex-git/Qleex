package com.qleex.common.outbox

import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.chat.ChatMessageEventData
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.payments.dto.TipEventData
import com.qleex.payments.enums.PaymentMode
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.support.enums.TicketCategory
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketType
import com.qleex.users.enums.Role
import com.qleex.waitlist.dto.WaitlistNotificationData
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

// `occurredAt` is intentionally NOT a field on the event — it is stamped by
// OutboxService.publish() using an injected Clock at persistence time. This
// keeps the contract call-site-trivial (callers just pass aggregateId + data)
// AND deterministic under time-travel tests without threading Clock through
// every service that publishes.
sealed class DomainEvent {
    abstract val type: DomainEventType
    abstract val aggregateId: UUID

    data class BookingCreated(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_CREATED
    }

    data class BookingConfirmed(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_CONFIRMED
    }

    data class BookingCancelled(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_CANCELLED
    }

    data class AutoNoShow(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.AUTO_NO_SHOW
    }

    data class Reminder24h(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.REMINDER_24H
    }

    /**
     * Deprecated 2026-05-22 — 1h reminder cadence dropped. Kept for outbox
     * deserialisation of any pre-drop rows still in `outbox_events` (the table
     * is drained on shutdown but a partial flight at the moment of deploy
     * could leave rows behind). DO NOT emit new instances of this event.
     */
    @Suppress("DEPRECATION")
    @Deprecated("1h reminder cadence dropped. Kept for outbox replay of pre-drop events only.")
    data class Reminder1h(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.REMINDER_1H
    }

    data class BookingCompleted(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_COMPLETED
    }

    data class BookingNoShow(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_NO_SHOW
    }

    data class BookingClientArrived(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_CLIENT_ARRIVED
    }

    data class AutoCompleted(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.AUTO_COMPLETED
    }

    data class ReviewCreated(
        override val aggregateId: UUID,
        val data: BookingNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.REVIEW_CREATED
    }

    data class ReviewReply(
        override val aggregateId: UUID,
        val data: ReviewReplyEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.REVIEW_REPLY
    }

    data class ImageProcessingRequested(
        override val aggregateId: UUID,
        val data: ImageProcessingData,
    ) : DomainEvent() {
        override val type = DomainEventType.IMAGE_PROCESSING_REQUESTED
    }

    data class TicketCreated(
        override val aggregateId: UUID,
        val data: TicketEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.TICKET_CREATED
    }

    data class TicketReplyAdded(
        override val aggregateId: UUID,
        val data: TicketEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.TICKET_REPLY_ADDED
    }

    data class TicketResolved(
        override val aggregateId: UUID,
        val data: TicketEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.TICKET_RESOLVED
    }

    data class TicketReopened(
        override val aggregateId: UUID,
        val data: TicketEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.TICKET_REOPENED
    }

    data class BookingRescheduled(
        override val aggregateId: UUID,
        val data: RescheduleEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_RESCHEDULED
    }

    data class TipReceived(
        override val aggregateId: UUID,
        val data: TipEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.TIP_RECEIVED
    }

    data class FavoriteMilestone(
        override val aggregateId: UUID,
        val data: FavoriteMilestoneData,
    ) : DomainEvent() {
        override val type = DomainEventType.FAVORITE_MILESTONE
    }

    data class RecurringSeriesCreated(
        override val aggregateId: UUID,
        val data: RecurringSeriesEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.RECURRING_SERIES_CREATED
    }

    data class RecurringSeriesCancelled(
        override val aggregateId: UUID,
        val data: RecurringSeriesEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.RECURRING_SERIES_CANCELLED
    }

    data class ChatMessageSent(
        override val aggregateId: UUID,
        val data: ChatMessageEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.CHAT_MESSAGE_SENT
    }

    data class RebookReminder(
        override val aggregateId: UUID,
        val data: RebookReminderEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.REBOOK_REMINDER
    }

    data class WaitlistSlotAvailable(
        override val aggregateId: UUID,
        val data: WaitlistNotificationData,
    ) : DomainEvent() {
        override val type = DomainEventType.WAITLIST_SLOT_AVAILABLE
    }

    data class DailySummary(
        override val aggregateId: UUID,
        val data: DailySummaryEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.DAILY_SUMMARY
    }

    data class BirthdayGreeting(
        override val aggregateId: UUID,
        val data: BirthdayGreetingEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.BIRTHDAY_GREETING
    }

    data class AftercareSent(
        override val aggregateId: UUID,
        val data: AftercareEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.AFTERCARE_SENT
    }

    data class GiftCardActivated(
        override val aggregateId: UUID,
        val data: GiftCardActivatedEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.GIFT_CARD_ACTIVATED
    }

    data class AbandonedBookingRecovery(
        override val aggregateId: UUID,
        val data: AbandonedBookingRecoveryEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.ABANDONED_BOOKING_RECOVERY
    }

    data class BookingMoved(
        override val aggregateId: UUID,
        val data: BookingMovedEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_MOVED
    }

    data class BookingReassigned(
        override val aggregateId: UUID,
        val data: BookingReassignedEventData,
    ) : DomainEvent() {
        override val type = DomainEventType.BOOKING_REASSIGNED
    }
}

data class ImageProcessingData(
    val photoId: UUID,
    val storageKey: String,
    val masterId: UUID,
)

data class RescheduleEventData(
    val oldBookingId: UUID,
    val newBookingId: UUID,
    val oldStartsAt: Instant,
    val newStartsAt: Instant,
    val oldEndsAt: Instant,
    val newEndsAt: Instant,
    val serviceId: UUID,
    val masterChatId: Long?,
    val clientChatId: Long?,
    val masterId: UUID,
    val clientId: UUID,
    val masterDisplayName: String,
    val serviceName: String,
    val masterTimezone: String,
    val wasRefunded: Boolean,
    val rescheduleCount: Int = 0,
    val priceKopecks: Long = 0L,
    val paymentMode: PaymentMode? = null,
    val depositPercent: Int? = null,
    val bookingNumber: String? = null,
)

data class TicketEventData(
    val ticketId: UUID,
    val authorId: UUID,
    val authorRole: Role,
    val type: TicketType,
    val category: TicketCategory,
    val severity: TicketSeverity,
    val subject: String?,
)

data class DailySummaryEventData(
    val masterId: UUID,
    val masterChatId: Long?,
    val masterName: String,
    val masterTimezone: String,
    val date: LocalDate,
    val bookings: List<DailySummaryBookingItem>,
    val firstBookingStartsAt: Instant?,
    val bookingCount: Int,
)

data class DailySummaryBookingItem(
    val bookingId: UUID,
    val bookingNumber: String,
    val startsAt: Instant,
    val serviceName: String,
    val clientName: String?,
    val clientRequest: String?,
)

data class BirthdayGreetingEventData(
    val masterId: UUID,
    val masterChatId: Long?,
    val masterName: String,
    val clientId: UUID,
    val clientChatId: Long?,
    val clientName: String?,
    val masterTimezone: String,
    val date: LocalDate,
)

data class AftercareEventData(
    val bookingId: UUID,
    val bookingNumber: String,
    val clientId: UUID,
    val clientChatId: Long?,
    val clientName: String?,
    val masterName: String,
    val masterTimezone: String,
    val aftercareContent: String,
    val serviceName: String,
)

data class GiftCardActivatedEventData(
    val giftCardId: UUID,
    val code: String,
    // V21 widened gift-card money columns to BIGINT; event payload must match
    // so a >21M ruble card does not silently overflow to a negative value in
    // downstream notification handlers.
    val amountKopecks: Long,
    val purchaserName: String?,
    val recipientName: String?,
    val recipientEmail: String?,
    val recipientPhone: String?,
    val message: String?,
    val masterName: String?,
    val expiresAt: Instant,
)

data class AbandonedBookingRecoveryEventData(
    val clientId: UUID,
    val clientChatId: Long?,
    val masterName: String,
    val masterSlug: String?,
    val serviceName: String,
    val desiredStart: Instant,
    val masterTimezone: String,
    val intentId: UUID,
    val masterId: UUID,
    val serviceId: UUID,
)

/**
 * PR-18 — enriched at publish time so the @Async email handler doesn't
 * need to hydrate the booking aggregate at delivery time. The names
 * captured here are the snapshot at reassignment moment — the correct
 * value for "your appointment was moved from X to Y" copy even if the
 * SalonMaster.displayName is later edited.
 *
 * All PR-18 fields default to null for backward-compat with in-flight
 * outbox rows from before PR-18 (the email handler skips on null
 * clientId; pre-PR-18 events stay TG-only as they always were —
 * though there's no TG handler subscribed to BOOKING_REASSIGNED today).
 *
 * `@JsonIgnoreProperties(ignoreUnknown = true)` (PR-18 review-fix LOW-3)
 * makes the forward-compat semantics explicit: a future producer that
 * emits additional fields can deserialize through this class without
 * throwing UnrecognizedPropertyException, regardless of which
 * ObjectMapper bean handles the payload (Spring's autoconfigured one
 * disables the strict default, but other ObjectMapper beans in the
 * codebase — e.g. Redis-cache mapper in CacheConfig — do not).
 */
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
data class BookingReassignedEventData(
    val bookingId: UUID,
    val oldSalonMasterId: UUID?,
    val newSalonMasterId: UUID?,
    val clientId: UUID? = null,
    val masterDisplayName: String? = null,
    val masterTimezone: String? = null,
    val serviceName: String? = null,
    val startsAt: Instant? = null,
    val oldSalonMasterName: String? = null,
    val newSalonMasterName: String? = null,
)

/**
 * In-place master move (drag-to-reschedule). Single booking row, time changed.
 * `notifyClient` gates the (future) client notification handler — the time is
 * already updated regardless, so reminders use the new time. Enriched display
 * fields + chat ids let a notify handler render without re-loading lazily.
 *
 * `@JsonIgnoreProperties(ignoreUnknown = true)` — same forward-compat rationale as
 * BookingReassignedEventData: a future producer may add fields without breaking
 * deserialization through non-Spring ObjectMapper beans.
 */
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
data class BookingMovedEventData(
    val bookingId: UUID,
    val oldStartsAt: Instant,
    val oldEndsAt: Instant,
    val newStartsAt: Instant,
    val newEndsAt: Instant,
    val notifyClient: Boolean,
    val clientId: UUID? = null,
    val masterId: UUID? = null,
    val masterDisplayName: String? = null,
    val serviceName: String? = null,
    val masterTimezone: String? = null,
    val masterChatId: Long? = null,
    val clientChatId: Long? = null,
    val bookingNumber: String? = null,
)
