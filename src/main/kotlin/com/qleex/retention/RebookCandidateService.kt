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
        val now = Instant.now(clock)
        val overdueCutoff = now.minus(properties.preFilterDays.toLong(), ChronoUnit.DAYS)
        val cooldownCutoff = now.minus(properties.cooldownDays.toLong(), ChronoUnit.DAYS)
        return bookingRepository.findRebookCandidatesKeyset(overdueCutoff, cooldownCutoff, properties.batchSize, lastClientId, lastMasterId)
    }
}
