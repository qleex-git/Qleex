package com.qleex.clientnotes.dto

import com.qleex.deposit.DepositRiskLevel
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
    // feature #1 «Депозит по риску» — the booking-time reliability signal. All null when the deposit-
    // risk feature is OFF (app.deposit.risk.enabled). Only ever for an existing client of this master,
    // so it adds no phone-enumeration surface. `recommendedDepositPercent` is what a deposit WOULD be
    // (charged only once payments are live).
    val reliabilityRisk: DepositRiskLevel? = null,
    val noShowCount: Int? = null,
    val lateCancelCount: Int? = null,
    val recommendedDepositPercent: Int? = null,
)

/**
 * Feature #1 «Депозит по риску» — the no-show reliability signal for a single existing client, lazily
 * fetched by the CRM client card (`GET /app/masters/me/clients/{clientId}/reliability`). Returned only
 * for one of THIS master's own clients (scoping gate) AND only when the deposit-risk feature is ON;
 * otherwise the endpoint returns null and the card renders no badge. Fields are non-null (unlike the
 * optional ones on [ClientLookupDto]) because this DTO only exists when there IS a signal to show.
 * `recommendedDepositPercent` is what a deposit WOULD be (charged only once payments are live).
 */
data class ClientReliabilityDto(
    val reliabilityRisk: DepositRiskLevel,
    val noShowCount: Int,
    val lateCancelCount: Int,
    val recommendedDepositPercent: Int,
)
