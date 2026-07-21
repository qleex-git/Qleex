package com.qleex.retention

import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.retention.dto.EligibilityEvaluation
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.enums.EligibilityResult
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@Service
class RebookEligibilityService(
    private val crmAssembler: ClientCrmAssembler,
    private val bookingRepository: BookingRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val properties: RebookProperties,
    private val clock: Clock,
) {
    fun evaluate(candidate: RebookCandidateProjection, sentTodayClientIds: Set<UUID>): EligibilityEvaluation {
        val now = Instant.now(clock)

        // Daily cap
        if (candidate.getClientId() in sentTodayClientIds) {
            return skip(EligibilityResult.DAILY_CAP_REACHED)
        }

        // Compute CRM metrics (reuse canonical source)
        val visitDates = bookingRepository.findCompletedVisitDatesByClientIdsAndMaster(
            listOf(candidate.getClientId()), candidate.getMasterId(),
        )
        val dates = visitDates.map { it.getStartsAt() }.sorted()
        val observedInterval = crmAssembler.computeInterval(dates)

        // Precedence lives in RebookIntervalResolver, not here. The service cadence is
        // only fetched when the client has no observed interval — the common (repeat
        // client) path costs no extra query.
        val serviceCadence = if (observedInterval == null) {
            masterServiceRepository.findRebookIntervalDaysById(candidate.getLastServiceId())
        } else {
            null
        }
        val interval = RebookIntervalResolver.resolve(observedInterval, serviceCadence)
            ?: return skip(EligibilityResult.INSUFFICIENT_HISTORY)

        val predicted = crmAssembler.computePrediction(candidate.getLastVisitAt(), interval.days)
        val overdueDays = crmAssembler.computeOverdue(predicted, now)
            ?: return skip(EligibilityResult.NOT_OVERDUE)

        if (overdueDays < properties.overdueThresholdDays) {
            return skip(EligibilityResult.NOT_OVERDUE)
        }

        // Quiet hours check
        val clientTz = resolveTimezone(candidate.getMasterTimezone())
        val localHour = now.atZone(clientTz).hour
        if (localHour < properties.quietHoursStart || localHour >= properties.quietHoursEnd) {
            return skip(EligibilityResult.OUTSIDE_QUIET_HOURS)
        }

        return EligibilityEvaluation(EligibilityResult.ELIGIBLE, overdueDays, predicted)
    }

    private fun resolveTimezone(timezone: String): ZoneId =
        try { ZoneId.of(timezone) } catch (_: Exception) { ZoneOffset.UTC }

    private fun skip(result: EligibilityResult) = EligibilityEvaluation(result)
}
