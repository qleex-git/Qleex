package com.qleex.common.outbox

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface OutboxRepository : JpaRepository<OutboxEvent, UUID> {
    fun findTop100ByProcessedAtIsNullOrderByCreatedAtAsc(): List<OutboxEvent>
}
