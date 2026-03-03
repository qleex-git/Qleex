package com.qleex.common.outbox

import java.time.Instant
import java.util.UUID

data class EventEnvelope(
    val version: Int = 1,
    val type: String,
    val aggregateId: UUID,
    val occurredAt: Instant,
    val data: Any,
)
