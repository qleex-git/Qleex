package com.qleex.bookings.dto

import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * Master-initiated walk-in booking (the client is physically present). Distinct from
 * [CreateBookingDto]: NO `@Future` on `startsAt` (a walk-in is "now" or a slot logged
 * for the current business day), and the client is identified either by an existing
 * CRM `clientId` OR by a `clientPhone` (+ optional name) that find-or-creates a minimal
 * phone-stub User. Skips email/abuse/lead-time guards; keeps slot-overlap validation.
 */
data class WalkInBookingDto(
    @field:NotNull val serviceId: UUID,
    val additionalServiceIds: List<UUID>? = null,
    // No @Future — a walk-in is the present (or a narrow recent window); the service
    // enforces the past bound. Still required.
    @field:NotNull val startsAt: Instant,
    // Client reference — supply exactly one of: clientId (an existing CRM client), clientPhone (a
    // promotable phone-stub), or clientName ALONE (a no-phone STUB — only when
    // app.clients.stub-contacts.enabled; T1.1). resolveClient enforces the choice.
    val clientId: UUID? = null,
    @field:Size(max = 120) val clientName: String? = null,
    @field:Size(max = 20) val clientPhone: String? = null,
    @field:Size(max = 500) val clientRequest: String? = null,
    /** Send the client a confirmation. Only honoured for a consented registered client. */
    val notifyClient: Boolean = false,
    /**
     * T0.4 — set when a salon OWNER logs a walk-in for one of their salon's masters. The booking
     * is on the owner's profile; this only adds salon_master_id so the no_salon_master_double_booking
     * GIST fires. Ignored unless the caller's profile is SALON_OWNER and the salonMaster is theirs.
     */
    val salonMasterId: UUID? = null,
    /**
     * V87 — optional room/chair/equipment this walk-in occupies. Honoured only when the
     * caller is a SALON_OWNER and the resource belongs to their salon; the DB guard
     * `no_resource_double_booking` makes the assignment atomic with the INSERT.
     */
    val salonResourceId: UUID? = null,
)
