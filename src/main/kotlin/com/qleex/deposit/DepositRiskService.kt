package com.qleex.deposit

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Immutable per-booking deposit decision — persisted on the Booking (idempotency + audit + CRM). */
data class DepositRiskDecision(
    val riskLevel: DepositRiskLevel,
    val depositRequired: Boolean,
    val recommendedDepositPercent: Int,
)

/**
 * Feature #1 «Депозит по риску» — deterministic client-reliability scoring → deposit decision.
 *
 * Pure heuristic over the client's booking history (no-show / late-cancel counts, completed-with-this-
 * master) — NO LLM (RU-immune, strategy §7). Graduated (strategy §3): a proven regular pays nothing; a
 * client with a flaking history or a cold-start stranger sees a deposit. Reads only the existing
 * indexed reputation queries (baseline partial indexes) — three indexed COUNTs, no new index.
 *
 * Rail-independent: returns the DECISION; [com.qleex.bookings.BookingService] persists it + drives
 * `depositPercentSnapshot`. The actual charge is gated separately by `app.payments.enabled`.
 * Returns null when the feature is off → callers keep the flat [com.qleex.payments.PaymentFlowProperties]
 * deposit %.
 */
@Service
class DepositRiskService(
    private val bookingRepository: BookingRepository,
    private val properties: DepositRiskProperties,
    private val clock: Clock,
) {
    fun evaluate(clientId: UUID, masterId: UUID, startsAt: Instant): DepositRiskDecision? {
        if (!properties.enabled) return null
        val now = Instant.now(clock)
        val noShows = bookingRepository.countNoShowsByClientSince(
            clientId, now.minus(properties.noShowWindowDays, ChronoUnit.DAYS),
        )
        val lateCancels = bookingRepository.countLateCancellationsByClientSince(
            clientId, now.minus(properties.lateCancelWindowDays, ChronoUnit.DAYS),
        )
        val completedWithMaster = bookingRepository.countByClientIdAndMasterIdAndStatus(
            clientId, masterId, BookingStatus.COMPLETED,
        )

        return when {
            // Red flags dominate even for a regular — repeated flaking earns a deposit.
            noShows >= properties.highRiskNoShowThreshold || lateCancels >= properties.highRiskLateCancelThreshold ->
                decision(DepositRiskLevel.HIGH, properties.highDepositPercent)
            // Proven regular with THIS master → trusted, no deposit. A single past slip (1 no-show /
            // late-cancel, below the HIGH threshold) is forgiven for a loyalty-proven regular — only
            // REPEATED flaking (the HIGH branch above) overrides loyalty.
            completedWithMaster >= properties.trustedRegularThreshold ->
                decision(DepositRiskLevel.LOW, 0)
            // Some flaking history (below the high threshold) → moderate deposit.
            noShows >= 1L || lateCancels >= 1L ->
                decision(DepositRiskLevel.MEDIUM, properties.baseDepositPercent)
            // Cold-start stranger (never completed with this master) → optional small deposit.
            completedWithMaster == 0L ->
                decision(DepositRiskLevel.MEDIUM, properties.newToMasterDepositPercent)
            // Returning, clean history, not yet a trusted regular → no deposit.
            else -> decision(DepositRiskLevel.LOW, 0)
        }
    }

    private fun decision(level: DepositRiskLevel, percent: Int) =
        DepositRiskDecision(level, depositRequired = percent > 0, recommendedDepositPercent = percent)
}
