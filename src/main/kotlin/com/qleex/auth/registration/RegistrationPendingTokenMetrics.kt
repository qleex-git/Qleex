package com.qleex.auth.registration

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

/**
 * Micrometer gauge publishing the count of registration_pending_tokens rows
 * that are both unconsumed AND not yet expired. Backs the
 * `RegistrationPendingRunaway` Prometheus alert in
 * `deploy/monitoring/prometheus/rules/auth-consent.yml`.
 *
 * Why "active" (not just "unconsumed"): the cleanup scheduler runs hourly,
 * so expired-but-not-purged rows can accumulate for up to ~60 min. Counting
 * them in the gauge would cause the alert to false-positive during normal
 * abandonment under any cleanup delay.
 *
 * Scrape semantics: the value is a cached AtomicLong refreshed every 60s (same
 * pattern as MasterModerationQueueGauge). It used to run the COUNT inside the
 * gauge callback — i.e. on the scrape thread, on every scrape, with no bound on
 * how long a loaded DB or an exhausted pool could hold it. A DB blip keeps the
 * last known value instead of flat-lining to 0 (which would also hide the very
 * flood the alert exists for).
 */
@Component
class RegistrationPendingTokenMetrics(
    private val repository: RegistrationPendingTokenRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(RegistrationPendingTokenMetrics::class.java)
    private val liveCount = AtomicLong(0)

    @PostConstruct
    fun register() {
        Gauge.builder("registration.pending.tokens.live", liveCount) { it.get().toDouble() }
            .description("Unconsumed-and-not-yet-expired registration_pending_tokens row count")
            .register(meterRegistry)
    }

    @EventListener(ApplicationReadyEvent::class)
    @Scheduled(fixedRate = 60_000)
    fun refresh() {
        try {
            liveCount.set(repository.countLiveActive(Instant.now(clock)))
        } catch (e: Exception) {
            log.warn("registration pending-token gauge refresh failed: {}", e.message)
        }
    }
}
