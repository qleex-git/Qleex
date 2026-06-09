package com.qleex.common.outbox

import java.util.UUID

interface DomainEventHandler {
    fun supportedTypes(): Set<DomainEventType>
    fun handle(type: DomainEventType, payload: String)

    /**
     * @param outboxEventId the id of the [OutboxEvent] being dispatched (NOT the
     * aggregate id). Handlers use it as the per-event TELEGRAM/PUSH/EMAIL dedup
     * key + [com.qleex.notifications.entity.NotificationDelivery.outboxEventId]
     * (FK to outbox_events(id)). It must be unique per event — one aggregate
     * (e.g. a booking) emits many events sharing a single aggregateId.
     */
    fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
        handle(type, payload)
    }
}
