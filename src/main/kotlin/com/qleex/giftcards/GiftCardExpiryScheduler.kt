package com.qleex.giftcards

import com.qleex.common.lock.SchedulerLockService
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
    private val lockService: SchedulerLockService,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 3 * * *")
    fun expireCards() {
        lockService.withLock("gift-card-expiry", Duration.ofMinutes(10)) {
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
