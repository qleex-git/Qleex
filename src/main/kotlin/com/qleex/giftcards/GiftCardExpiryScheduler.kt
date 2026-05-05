package com.qleex.giftcards

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

// Retention-only: marks expired gift cards in DB (no provider call).
// Runs regardless of `app.payments.enabled` so cards purchased during a
// previous flag-ON window still expire on schedule.
@Component
class GiftCardExpiryScheduler(
    private val giftCardService: GiftCardService,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 3 * * *")
    fun expireCards() {
        executor.execute(
            JobConfig(
                name = "gift-card-expiry",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            val count = giftCardService.expireCards()
            if (count > 0) log.info("gift_card_expiry: expired {} cards", count)
        }
    }
}
