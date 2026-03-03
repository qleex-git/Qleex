package com.qleex.common.outbox

interface DomainEventHandler {
    fun supportedTypes(): Set<DomainEventType>
    fun handle(type: DomainEventType, payload: String)
}
