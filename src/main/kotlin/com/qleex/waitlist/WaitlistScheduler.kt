package com.qleex.waitlist

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Component
class WaitlistScheduler(
    private val repository: WaitlistEntryRepository,
    private val waitlistService: WaitlistService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 * * * *")
    fun processExpiryAndProgression() {
        executor.execute(
            JobConfig(
                name = "waitlist-lifecycle",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.LIFECYCLE,
                batchSize = 100,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val now = Instant.now(clock)

            val expiredActive = expireActiveEntries(now)
            val expiredOfferMasterDates = collectExpiredOfferMasterDates(now)
            val expiredOffers = expireOfferedEntries(now)

            if (expiredActive > 0) {
                meterRegistry.counter("waitlist.expired_entries").increment(expiredActive.toDouble())
                log.info("Expired {} active waitlist entries", expiredActive)
            }
            if (expiredOffers > 0) {
                meterRegistry.counter("waitlist.expired_offers").increment(expiredOffers.toDouble())
                log.info("Expired {} offered waitlist entries", expiredOffers)
            }

            // Progression: for each expired offer, try next in queue
            val today = LocalDate.now(clock)
            for ((masterId, date) in expiredOfferMasterDates) {
                if (date.isBefore(today)) continue
                try {
                    waitlistService.evaluateWaitlistForDate(masterId, date, "OFFER_EXPIRED")
                } catch (e: Exception) {
                    log.error("Failed to evaluate waitlist for {}:{}: {}", masterId, date, e.message)
                }
            }
        }
    }

    // NOTE: no @Transactional here — these are invoked from
    // processExpiryAndProgression() within the SAME bean, so a proxy-based
    // @Transactional would be bypassed (self-invocation) and silently do
    // nothing. The transaction is provided by the @Transactional @Modifying
    // methods on WaitlistEntryRepository (a proxied bean), which IS applied.
    fun expireActiveEntries(now: Instant): Int =
        repository.expireActiveEntries(now)

    fun collectExpiredOfferMasterDates(now: Instant): List<Pair<UUID, LocalDate>> =
        repository.findExpiredOfferMasterDates(now).map { row ->
            @Suppress("UNCHECKED_CAST")
            Pair(row[0] as UUID, row[1] as LocalDate)
        }

    fun expireOfferedEntries(now: Instant): Int =
        repository.expireOfferedEntries(now)
}
