package com.qleex.common.outbox

import java.util.UUID

interface DomainEventHandler {
    fun supportedTypes(): Set<DomainEventType>
    fun handle(type: DomainEventType, payload: String)
    fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        handle(type, payload)
    }
}
