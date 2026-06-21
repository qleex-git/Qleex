package com.qleex.bookings.dto

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.util.UUID

/**
 * MASTER in-place "move" (drag-to-reschedule). Mutates the same booking row's
 * time — no cancel+recreate, no payment reconciliation, no MAX_RESCHEDULES burn.
 *
 * Intentionally NOT `@field:Future`: a master may move a booking to slightly past
 * "now" (e.g. dragging a running appointment earlier); the service bounds plausibility
 * via slot/schedule validation instead.
 *
 * `moveId` — client-generated idempotency key. The deferred-undo flush + a normal
 * retry can deliver the same move twice; the server dedups on this key.
 * `validateOnly` — dry-run for the live overlap-ghost (validate, no save/publish).
 * `notifyClient` — gate the client notification (fires only on a real commit).
 */
data class MoveBookingDto(
    @field:NotNull val startsAt: Instant,
    @field:NotNull val moveId: UUID,
    val validateOnly: Boolean = false,
    val notifyClient: Boolean = false,
    /**
     * T0.7 — optional new duration for a resize (drag the block's bottom edge). When null the move
     * preserves the booking's current visible length; when set, endsAt = startsAt + this duration.
     * Validated only when present (Bean Validation skips null).
     */
    @field:Min(5) @field:Max(1440) val durationMinutes: Int? = null,
)
