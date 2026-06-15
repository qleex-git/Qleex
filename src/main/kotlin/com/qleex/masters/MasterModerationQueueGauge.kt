package com.qleex.masters

import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.repository.MasterProfileRepository
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * Moderation-queue observability (mirrors MasterCatalogService's cached-count
 * gauge pattern). Two gauges drive the "~1 рабочий день" SLA the master cabinet
 * banner promises:
 *
 *  - `masters_moderation_pending_count` — how many profiles await review.
 *  - `masters_moderation_oldest_pending_age_seconds` — age of the oldest pending
 *    submission (the primary SLA-breach signal). 0 when the queue is empty.
 *
 * Cached AtomicLongs refreshed every 60s + primed at startup, so a Prometheus
 * scrape never triggers a COUNT/MIN query directly.
 */
@Component
class MasterModerationQueueGauge(
    private val masterProfileRepository: MasterProfileRepository,
    private val clock: Clock,
    meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val pendingCount = AtomicLong(0)
    private val oldestPendingAgeSeconds = AtomicLong(0)

    init {
        Gauge.builder("masters_moderation_pending_count", pendingCount) { it.get().toDouble() }
            .description("Master profiles currently awaiting moderation (PENDING)")
            .register(meterRegistry)
        Gauge.builder("masters_moderation_oldest_pending_age_seconds", oldestPendingAgeSeconds) { it.get().toDouble() }
            .description("Age in seconds of the oldest pending master-moderation submission (0 when queue empty)")
            .register(meterRegistry)
    }

    @EventListener(ApplicationReadyEvent::class)
    @Scheduled(fixedRate = 60_000)
    fun refresh() {
        try {
            pendingCount.set(masterProfileRepository.countByModerationStatus(MasterModerationStatus.PENDING))
            val oldest = masterProfileRepository.findOldestPendingSubmittedAt()
            oldestPendingAgeSeconds.set(
                if (oldest == null) 0L else Duration.between(oldest, clock.instant()).seconds.coerceAtLeast(0L),
            )
        } catch (e: Exception) {
            // Keep last-known values on a transient DB blip (matches the catalog gauge).
            log.warn("master-moderation queue gauge refresh failed: {}", e.message)
        }
    }
}
