package com.qleex.common.outbox

enum class DomainEventType(val aggregateType: String) {
    // Booking
    BOOKING_CREATED("BOOKING"),
    BOOKING_CONFIRMED("BOOKING"),
    BOOKING_CANCELLED("BOOKING"),
    BOOKING_COMPLETED("BOOKING"),
    BOOKING_NO_SHOW("BOOKING"),
    BOOKING_RESCHEDULED("BOOKING"),
    // BOOKING_CLIENT_ARRIVED — emitted by BookingLifecycleCommandService.
    // No handler today; the outbox row is intentional (lifecycle audit +
    // future subscribers). See the rationale comment at the publish call site.
    BOOKING_CLIENT_ARRIVED("BOOKING"),
    BOOKING_REASSIGNED("BOOKING"),
    // In-place master "move" (drag-to-reschedule). Distinct from BOOKING_RESCHEDULED
    // (client cancel+recreate) — same booking row, new time, no payment reconciliation.
    BOOKING_MOVED("BOOKING"),
    AUTO_NO_SHOW("BOOKING"),
    AUTO_COMPLETED("BOOKING"),
    REMINDER_24H("BOOKING"),

    /**
     * Deprecated 2026-05-22. The 1h reminder cadence was dropped (product
     * decision — memory note drop-reminder-1h-backend.md). NEW outbox entries
     * are NOT emitted with this type. The enum value is preserved because
     * historical rows in `audit_events` reference it by name and the V25
     * hash-chain replay would fail integrity verification on a missing enum
     * variant. DO NOT delete.
     */
    @Deprecated("1h reminder cadence dropped 2026-05-22. Kept for audit-chain replay only.")
    REMINDER_1H("BOOKING"),

    // Review
    REVIEW_CREATED("REVIEW"),
    REVIEW_REPLY("REVIEW"),

    // Payment
    // F83: PAYMENT_AUTHORIZED / PAYMENT_CAPTURED / PAYMENT_VOIDED /
    // PAYMENT_PARTIAL_CAPTURED / PAYMENT_REFUNDED were dead-on-arrival —
    // never published via OutboxService.publish() (PaymentService logs
    // direct via auditService.log instead) and no DomainEvent subclass
    // existed. Removed to keep the enum honest. If outbox-routed payment
    // events become a roadmap item, they should be re-introduced together
    // with their DomainEvent subclasses + handler registrations.
    TIP_RECEIVED("PAYMENT"),

    // Master
    // F84: MASTER_PROFILE_UPDATED removed — declared but had no DomainEvent
    // subclass and no handler. Dead enum entry. Profile updates currently
    // bypass the outbox; if event-driven routing becomes needed (e.g. for
    // search reindex), add the type back together with publisher + handler.
    IMAGE_PROCESSING_REQUESTED("MASTER"),

    // Favorite
    FAVORITE_MILESTONE("MASTER"),

    // Recurring
    RECURRING_SERIES_CREATED("RECURRING_BOOKING"),
    RECURRING_SERIES_CANCELLED("RECURRING_BOOKING"),

    // Ticket
    TICKET_CREATED("TICKET"),
    TICKET_REPLY_ADDED("TICKET"),
    TICKET_RESOLVED("TICKET"),
    TICKET_REOPENED("TICKET"),

    // Chat
    CHAT_MESSAGE_SENT("CHAT"),

    // Retention
    REBOOK_REMINDER("RETENTION"),

    // Waitlist
    WAITLIST_SLOT_AVAILABLE("WAITLIST"),

    // Daily Summary
    DAILY_SUMMARY("NOTIFICATION"),

    // CRM v3
    BIRTHDAY_GREETING("NOTIFICATION"),
    AFTERCARE_SENT("NOTIFICATION"),

    // Gift cards
    GIFT_CARD_ACTIVATED("NOTIFICATION"),

    // Abandoned booking recovery
    ABANDONED_BOOKING_RECOVERY("NOTIFICATION"),
}
