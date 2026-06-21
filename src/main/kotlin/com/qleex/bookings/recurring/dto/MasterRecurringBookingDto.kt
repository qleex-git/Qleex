package com.qleex.bookings.recurring.dto

import jakarta.validation.constraints.FutureOrPresent
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotNull
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * T1.3 — a MASTER setting up a recurring series FOR one of their existing clients (the client flow
 * has its own DTO). The client must already exist (created via a walk-in / booking); identified by
 * `clientId`. The first occurrence is `startsAt`; cadence is every `intervalWeeks` (1..4).
 */
data class MasterRecurringBookingDto(
    @field:NotNull val clientId: UUID,
    @field:NotNull val serviceId: UUID,
    // First occurrence must not be in the past (a recurring series schedules forward) — else the
    // generator would back-fill past occurrences up to the catch-up cap.
    @field:NotNull @field:FutureOrPresent val startsAt: Instant,
    @field:NotNull @field:Min(1) @field:Max(4) val intervalWeeks: Int,
    val endsOn: LocalDate? = null,
)
