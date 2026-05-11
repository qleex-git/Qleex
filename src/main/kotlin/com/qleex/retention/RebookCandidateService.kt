package com.qleex.retention

import com.qleex.bookings.repository.BookingRepository
import com.qleex.retention.dto.RebookCandidateProjection
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class RebookCandidateService(
    private val bookingRepository: BookingRepository,
    private val properties: RebookProperties,
    private val clock: Clock,
) {
    fun fetchPage(lastClientId: UUID?, lastMasterId: UUID?): List<RebookCandidateProjection> {
        // Both must be null (first page) or both non-null (subsequent pages).
        // A half-null cursor causes (client_id, master_id) > (X, NULL) which PostgreSQL
        // evaluates to UNKNOWN (treated as false), silently resetting to page 1.
        require((lastClientId == null) == (lastMasterId == null)) {
            "lastClientId and lastMasterId must be both null or both non-null"
        }
        val now = Instant.now(clock)
        val overdueCutoff = now.minus(properties.preFilterDays.toLong(), ChronoUnit.DAYS)
        val cooldownCutoff = now.minus(properties.cooldownDays.toLong(), ChronoUnit.DAYS)
        return bookingRepository.findRebookCandidatesKeyset(overdueCutoff, cooldownCutoff, properties.batchSize, lastClientId, lastMasterId)
    }
}
