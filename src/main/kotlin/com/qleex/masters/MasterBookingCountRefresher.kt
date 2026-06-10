package com.qleex.masters

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.repository.MasterProfileRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Hourly refresh of the denormalized rolling-30d COMPLETED-visit count
 * (`master_profiles.bookings_30d_count`), powering the public "N записей за
 * месяц" social-proof chip off the hot catalog read-path.
 *
 * Delta-write: [MasterProfileRepository.refreshBookings30dCounts] touches only
 * masters whose count changed; [zeroStaleBookings30dCounts] zeroes only
 * currently-nonzero masters who dropped out of the window. Primed on startup so
 * the chip is correct from the first request (not 0 until the first hourly tick).
 *
 * Multi-instance safe: runs under the [ScheduledJobExecutor] singleton lock.
 */
@Component
class MasterBookingCountRefresher(
    private val masterProfileRepository: MasterProfileRepository,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @EventListener(ApplicationReadyEvent::class)
    @Scheduled(fixedDelayString = "\${app.scheduling.bookings-30d-refresh-delay:3600000}")
    fun refresh() {
        executor.execute(
            JobConfig(
                name = "bookings-30d-refresh",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.ANALYTICS,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val updated = masterProfileRepository.refreshBookings30dCounts()
            val zeroed = masterProfileRepository.zeroStaleBookings30dCounts()
            // Observability for the denorm cache on the hot catalog path: a sudden
            // spike or a flatline (always 0) signals stale/diverging counts (e.g. a
            // completed_at or timezone regression). Surfaced as counters for Grafana.
            meterRegistry.counter("master.bookings_30d_count.refresh", "outcome", "updated").increment(updated.toDouble())
            meterRegistry.counter("master.bookings_30d_count.refresh", "outcome", "zeroed").increment(zeroed.toDouble())
            if (updated > 0 || zeroed > 0) {
                log.debug("bookings_30d_count refresh: {} updated, {} zeroed", updated, zeroed)
            }
        }
    }
}
