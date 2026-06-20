package com.qleex.clientnotes.dto

import java.time.Instant
import java.util.UUID

/**
 * Result of the walk-in dup-lookup (`GET /app/masters/me/clients/lookup?phone=`). Deliberately
 * minimal: enough to render the "Это Аня? (визит 12 мая)" chip and pre-select the client, but
 * NOTHING that would turn the endpoint into a phone-enumeration oracle. Only ever returned for a
 * phone that already belongs to one of THIS master's clients; a stranger's phone returns null.
 */
data class ClientLookupDto(
    val clientId: UUID,
    val name: String?,
    /** Masked to country-code only (`+7***`) — the master already knows the full number they typed. */
    val maskedPhone: String,
    val lastVisitAt: Instant?,
    val completedVisits: Long,
    /** Last COMPLETED service with this master — pre-selects the walk-in/«Записать» form. */
    val lastServiceId: UUID?,
)
