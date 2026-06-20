package com.qleex.common.outbox

import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant

@Service
class OutboxService(
    private val outboxRepository: OutboxRepository,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    fun publish(event: DomainEvent) {
        // occurredAt is stamped here (not on the event itself) so every publish
        // uses the injected Clock and time-travel tests see deterministic
        // timestamps without the caller threading Clock everywhere.
        val envelope = EventEnvelope(
            version = 1,
            type = event.type.name,
            aggregateId = event.aggregateId,
            occurredAt = Instant.now(clock),
            data = when (event) {
                is DomainEvent.BookingCreated -> event.data
                is DomainEvent.BookingConfirmed -> event.data
                is DomainEvent.BookingCancelled -> event.data
                is DomainEvent.AutoNoShow -> event.data
                is DomainEvent.Reminder24h -> event.data
                is DomainEvent.Reminder1h -> event.data
                is DomainEvent.BookingCompleted -> event.data
                is DomainEvent.BookingNoShow -> event.data
                is DomainEvent.BookingRescheduled -> event.data
                is DomainEvent.ReviewCreated -> event.data
                is DomainEvent.ReviewReply -> event.data
                is DomainEvent.ImageProcessingRequested -> event.data
                is DomainEvent.TicketCreated -> event.data
                is DomainEvent.TicketReplyAdded -> event.data
                is DomainEvent.TicketResolved -> event.data
                is DomainEvent.TicketReopened -> event.data
                is DomainEvent.TipReceived -> event.data
                is DomainEvent.BookingClientArrived -> event.data
                is DomainEvent.AutoCompleted -> event.data
                is DomainEvent.FavoriteMilestone -> event.data
                is DomainEvent.RecurringSeriesCreated -> event.data
                is DomainEvent.RecurringSeriesCancelled -> event.data
                is DomainEvent.ChatMessageSent -> event.data
                is DomainEvent.RebookReminder -> event.data
                is DomainEvent.WaitlistSlotAvailable -> event.data
                is DomainEvent.DailySummary -> event.data
                is DomainEvent.BirthdayGreeting -> event.data
                is DomainEvent.AftercareSent -> event.data
                is DomainEvent.GiftCardActivated -> event.data
                is DomainEvent.AbandonedBookingRecovery -> event.data
                is DomainEvent.BookingReassigned -> event.data
                is DomainEvent.BookingMoved -> event.data
            },
        )
        val json = objectMapper.writeValueAsString(envelope)
        // F76: OutboxEvent.createdAt defaults to wall-clock Instant.now() in
        // its ctor; pass through the same envelope timestamp so test clocks
        // see consistent values and the row's createdAt agrees with the
        // payload's `occurredAt` (sort order is by created_at ASC).
        outboxRepository.save(
            OutboxEvent(
                aggregateType = event.type.aggregateType,
                aggregateId = event.aggregateId,
                eventType = event.type.name,
                payload = json,
                createdAt = envelope.occurredAt,
            )
        )
    }
}
