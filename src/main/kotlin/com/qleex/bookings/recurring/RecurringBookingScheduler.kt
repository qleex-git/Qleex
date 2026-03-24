package com.qleex.bookings.recurring

import com.qleex.bookings.recurring.repository.RecurringBookingRepository
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Pageable
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

@Component
class RecurringBookingScheduler(
    private val recurringBookingService: RecurringBookingService,
    private val recurringBookingRepository: RecurringBookingRepository,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${app.scheduling.recurring-booking-delay:600000}")
    fun generate() {
        executor.execute(
            JobConfig(
                name = "recurring-booking-gen",
                lockLease = Duration.ofMinutes(9),
                jobCategory = JobCategory.LIFECYCLE,
                batchSize = 100,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val horizon = LocalDate.now(clock).plusDays(RecurrencePolicy.GENERATION_HORIZON_DAYS)
            val batch = recurringBookingRepository.findActiveReadyToGenerate(
                horizon, Pageable.ofSize(200),
            )
            log.debug("Processing {} recurring series", batch.size)
            var created = 0
            var failed = 0
            for (series in batch) {
                try {
                    recurringBookingService.processSeriesGeneration(series)
                    created++
                } catch (e: Exception) {
                    log.error("Failed for series {}: {}", series.id, e.message)
                    failed++
                }
            }
            if (created > 0 || failed > 0) {
                log.info("Recurring generation: processed={}, failed={}", created, failed)
            }
        }
    }
}
