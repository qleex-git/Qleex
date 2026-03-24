package com.qleex.giftcards

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

@Component
class GiftCardExpiryScheduler(
    private val giftCardRepository: GiftCardRepository,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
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
            val expired = giftCardRepository.findExpired(
                listOf(GiftCardStatus.ACTIVE, GiftCardStatus.PARTIALLY_USED),
                Instant.now(clock),
            )
            if (expired.isNotEmpty()) {
                expired.forEach { it.status = GiftCardStatus.EXPIRED }
                giftCardRepository.saveAll(expired)
                log.info("gift_card_expiry: expired {} cards", expired.size)
            }
        }
    }
}
