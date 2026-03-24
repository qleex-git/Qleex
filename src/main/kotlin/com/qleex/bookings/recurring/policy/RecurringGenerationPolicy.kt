package com.qleex.bookings.recurring.policy

import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import java.time.LocalDate

class RecurringGenerationPolicy(
    private val maxConsecutiveSkips: Int = 8,
    private val noShowBlockThreshold: Int = 3,
) {
    /**
     * Evaluate whether a recurring series should continue or be cancelled.
     * Priority order (first matching wins):
     * 1. Master inactive → MASTER_INACTIVE
     * 2. Service inactive → SERVICE_INACTIVE
     * 3. Recent no-shows ≥ threshold → NO_SHOW_POLICY
     * 4. Consecutive skips ≥ max → UNGENERATABLE
     * 5. Otherwise → Continue
     */
    fun evaluateSeriesContinuation(
        masterActive: Boolean,
        serviceActive: Boolean,
        consecutiveSkips: Int,
        recentNoShowCount: Int,
    ): ContinuationDecision {
        if (!masterActive) return ContinuationDecision.Cancel(SeriesCancellationReason.MASTER_INACTIVE)
        if (!serviceActive) return ContinuationDecision.Cancel(SeriesCancellationReason.SERVICE_INACTIVE)
        if (recentNoShowCount >= noShowBlockThreshold) return ContinuationDecision.Cancel(SeriesCancellationReason.NO_SHOW_POLICY)
        if (consecutiveSkips >= maxConsecutiveSkips) return ContinuationDecision.Cancel(SeriesCancellationReason.UNGENERATABLE)
        return ContinuationDecision.Continue
    }

    /**
     * Whether the series has naturally expired.
     * nextOccurrenceDate > endsOn → expired. Same-day occurrence is still valid.
     * endsOn = null → never expires (indefinite series).
     */
    fun isExpired(nextOccurrenceDate: LocalDate, endsOn: LocalDate?): Boolean = endsOn != null && nextOccurrenceDate.isAfter(endsOn)

    sealed class ContinuationDecision {
        data object Continue : ContinuationDecision()
        data class Cancel(val reason: SeriesCancellationReason) : ContinuationDecision()
    }
}
