package com.qleex.analytics

import com.qleex.analytics.catalog.EventValidator
import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.entity.AnalyticsEvent
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.telemetry.MetricNames
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@Service
class AnalyticsEventService(
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val objectMapper: ObjectMapper,
    private val eventValidator: EventValidator,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Fire-and-forget: analytics events are best-effort, not transactional.
    // Failure is silent (no caller notification). Acceptable for analytics.
    // Audit (AuditService) currently follows the same best-effort async pattern;
    // if durable audit delivery becomes a requirement, switch to outbox transport.
    @Async
    fun trackEvents(
        events: List<TrackEventDto>,
        userId: UUID?,
        ipAddress: String?,
        userAgent: String?,
    ) {
        events.forEach { eventValidator.validate(it) }
        meterRegistry.counter(MetricNames.ANALYTICS_EVENT_INGESTED).increment(events.size.toDouble())
        val entities = events.map { dto ->
            AnalyticsEvent(
                eventName = dto.eventName,
                userId = userId,
                sessionId = dto.sessionId,
                properties = sanitizeProperties(dto.properties)?.let { objectMapper.writeValueAsString(it) },
                pageUrl = dto.pageUrl,
                referrer = dto.referrer,
                deviceType = dto.deviceType,
                platform = dto.platform,
                ipAddress = ipAddress,
                userAgent = userAgent,
                eventVersion = dto.eventVersion ?: 1,
                createdAt = dto.timestamp?.let { Instant.ofEpochMilli(it) } ?: Instant.now(),
            )
        }
        analyticsEventRepository.saveAll(entities)
    }

    private fun sanitizeProperties(props: Map<String, Any?>?): Map<String, Any?>? {
        if (props.isNullOrEmpty()) return props
        val stripped = props.keys.filter { it.lowercase() in PII_KEYS }
        if (stripped.isEmpty()) return props
        log.warn("Stripped PII keys from analytics event: {}", stripped)
        val result = props.filterKeys { it.lowercase() !in PII_KEYS }
        return result.ifEmpty { null }
    }

    companion object {
        private val PII_KEYS = setOf(
            "email", "mail", "email_address",
            "phone", "telephone", "tel", "phone_number",
            "password", "passwd", "secret", "token",
            "ssn", "passport", "inn",
            "card_number", "card", "cvv", "cvc",
            "first_name", "last_name", "surname", "full_name",
            "firstname", "lastname",
            "address", "zip", "postal_code",
        )
    }
}
