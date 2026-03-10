package com.qleex.payments

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

@Component
class DeviceTrustExpirationScheduler(
    private val deviceTrustService: DeviceTrustService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelay = 300_000) // every 5 min
    fun expireDevices() {
        try {
            deviceTrustService.expireDevices()
        } catch (e: Exception) {
            log.error("Error expiring device trust: {}", e.message, e)
            meterRegistry.counter("device_trust.expiration.error").increment()
        }
    }
}
