package com.qleex.common.outbox

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/**
 * Wave 2c — per-handler dedup row.
 *
 * One row per (outbox_event_id, handler_name). `processedAt` non-null
 * means the handler succeeded; on replay the handler short-circuits.
 * Null `processedAt` with `attempts > 0` means the handler failed and
 * will be retried on the next [OutboxProcessingService] tick.
 *
 * Composite PK keeps the dedup invariant at the DB level — even under
 * concurrent OutboxProcessingService instances the (event, handler) row
 * is unique by construction.
 */
@Entity
@Table(name = "outbox_handler_runs")
class OutboxHandlerRun(
    @EmbeddedId
    val id: OutboxHandlerRunId,

    @Column(name = "processed_at")
    var processedAt: Instant? = null,

    @Column(name = "attempts", nullable = false)
    var attempts: Int = 0,

    @Column(name = "last_error", columnDefinition = "TEXT")
    var lastError: String? = null,

    @Column(name = "last_attempted_at")
    var lastAttemptedAt: Instant? = null,
)

@Embeddable
data class OutboxHandlerRunId(
    @Column(name = "outbox_event_id", nullable = false)
    val outboxEventId: UUID,

    @Column(name = "handler_name", nullable = false)
    val handlerName: String,
) : Serializable
