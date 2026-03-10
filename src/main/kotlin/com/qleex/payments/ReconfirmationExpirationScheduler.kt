package com.qleex.payments

import com.qleex.payments.repository.PaymentReconfirmationIntentRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

@Component
class ReconfirmationExpirationScheduler(
    private val reconfirmationIntentRepository: PaymentReconfirmationIntentRepository,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 60_000)
    @Transactional
    fun expireReconfirmationIntents() {
        try {
            val now = Instant.now()
            reconfirmationIntentRepository.findExpiredPendingIntents(now).forEach { intent ->
                intent.status = "EXPIRED"
                intent.updatedAt = Instant.now()
                reconfirmationIntentRepository.save(intent)
                meterRegistry.counter("reconfirmation_intents.expired").increment()
                log.info("Reconfirmation intent {} expired", intent.id)
            }
        } catch (e: Exception) {
            log.error("Error expiring reconfirmation intents: {}", e.message, e)
        }
    }
}
