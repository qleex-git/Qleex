package com.qleex.analytics.catalog

import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.telemetry.MetricNames
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Observational validator for analytics events.
 * NEVER throws — validation is counters + logs only.
 * Unknown/invalid events are still saved (forward compatibility).
 */
@Component
class EventValidator(private val meterRegistry: MeterRegistry) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun validate(event: TrackEventDto) {
        val version = event.eventVersion ?: 1
        val definition = EventCatalog.find(event.eventName, version)

        if (definition == null) {
            if (event.eventName in EventCatalog.allNames) {
                meterRegistry.counter(
                    "qleex.analytics.event.version_mismatch",
                    "event", event.eventName, "version", version.toString(),
                ).increment()
                log.warn("Event '{}' v{} not in catalog (known at other versions)", event.eventName, version)
            } else {
                meterRegistry.counter(MetricNames.ANALYTICS_EVENT_UNKNOWN).increment()
                log.warn("Unknown analytics event: {}", event.eventName)
            }
            return
        }

        val props = event.properties?.keys ?: emptySet()
        val missing = definition.requiredProps - props
        if (missing.isNotEmpty()) {
            meterRegistry.counter(MetricNames.ANALYTICS_EVENT_MISSING_PROP, "event", event.eventName).increment()
            log.warn("Event '{}' missing required props: {}", event.eventName, missing)
        }
    }
}
