package com.qleex.payments

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class BindingExpirationScheduler(
    private val savedPaymentMethodService: SavedPaymentMethodService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 60_000)
    fun expireBindingIntents() {
        try {
            savedPaymentMethodService.expireBindingIntents()
        } catch (e: Exception) {
            log.error("Error expiring binding intents: {}", e.message, e)
            meterRegistry.counter("binding_intents.expired.error").increment()
        }
    }
}
