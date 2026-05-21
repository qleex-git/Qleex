package com.qleex.analytics

import com.qleex.analytics.catalog.EventValidator
import com.qleex.analytics.dto.TrackEventConstraints
import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.entity.AnalyticsEvent
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.telemetry.MetricNames
import com.qleex.consent.ConsentProperties
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.Locale
import java.util.UUID

@Service
class AnalyticsEventService(
    private val analyticsEventRepository: AnalyticsEventRepository,
    private val objectMapper: ObjectMapper,
    private val eventValidator: EventValidator,
    private val meterRegistry: MeterRegistry,
    private val consentService: ConsentService,
    private val consentProperties: ConsentProperties,
    private val reducer: AnalyticsEventReducer,
    // B7 — Clock injection for deterministic createdAt fallback (M6).
    // Previously storeEvents used `Instant.now()` directly, breaking the
    // project-wide Clock invariant.
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // B7 — Routed through `analyticsExecutor` (separate from `auditExecutor`)
    // so a spike of analytics writes can't saturate the security-critical audit
    // pipeline. Analytics is loss-tolerant; `analyticsExecutor` uses
    // `DiscardOldestPolicy` so saturated queue drops oldest events rather than
    // blocking the caller. Audit stays on `auditExecutor` + CALLER_RUNS.
    //
    // Fire-and-forget: analytics events are best-effort, not transactional.
    // Validation runs before consent gate: malformed/unknown event telemetry
    // still matters operationally even for dropped traffic.
    @Async("analyticsExecutor")
    fun trackEvents(
        events: List<TrackEventDto>,
        userId: UUID?,
        deviceId: String?,
        ipAddress: String?,
        userAgent: String?,
    ) {
        if (events.isEmpty()) return

        events.forEach { eventValidator.validate(it) }
        meterRegistry.counter(MetricNames.ANALYTICS_EVENT_INGESTED).increment(events.size.toDouble())

        // Missing-header observability — independent of enforcement outcome
        if (deviceId == null && userId == null) {
            meterRegistry.counter(MetricNames.CONSENT_DEVICE_ID_MISSING).increment()
        }

        if (!consentProperties.enforceOnAnalytics) {
            storeEvents(events, userId, ipAddress, userAgent)
            return
        }

        val mode = consentService.getEffectiveAnalyticsMode(userId, deviceId)
        when (mode) {
            AnalyticsConsentMode.OFF -> {
                meterRegistry.counter(MetricNames.CONSENT_EVENTS_DROPPED).increment(events.size.toDouble())
            }
            AnalyticsConsentMode.REDUCED -> {
                meterRegistry.counter(MetricNames.CONSENT_EVENTS_REDUCED).increment(events.size.toDouble())
                storeEvents(events.map(reducer::reduce), userId = null, ipAddress = null, userAgent = null)
            }
            AnalyticsConsentMode.FULL -> {
                meterRegistry.counter(MetricNames.CONSENT_EVENTS_FULL).increment(events.size.toDouble())
                storeEvents(events, userId, ipAddress, userAgent)
            }
        }
    }

    private fun storeEvents(events: List<TrackEventDto>, userId: UUID?, ipAddress: String?, userAgent: String?) {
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
                createdAt = dto.timestamp?.let { Instant.ofEpochMilli(it) } ?: Instant.now(clock),
            )
        }
        analyticsEventRepository.saveAll(entities)
    }

    private fun sanitizeProperties(props: Map<String, Any?>?): Map<String, Any?>? {
        if (props.isNullOrEmpty()) return props
        val stripped = mutableListOf<String>()
        val truncated = mutableListOf<String>()
        val result = LinkedHashMap<String, Any?>(props.size.coerceAtMost(TrackEventConstraints.MAX_PROPERTY_ENTRIES))
        for ((rawKey, rawValue) in props) {
            if (result.size >= TrackEventConstraints.MAX_PROPERTY_ENTRIES) break
            val keyNorm = rawKey.lowercase(Locale.ROOT)
            if (keyNorm in PII_KEYS) {
                stripped += rawKey
                continue
            }
            val key = if (rawKey.length > TrackEventConstraints.MAX_PROPERTY_KEY_LEN) {
                truncated += rawKey
                rawKey.substring(0, TrackEventConstraints.MAX_PROPERTY_KEY_LEN)
            } else {
                rawKey
            }
            val value = when (rawValue) {
                is String -> {
                    val truncatedValue = if (rawValue.length > TrackEventConstraints.MAX_PROPERTY_VALUE_LEN) {
                        truncated += key
                        rawValue.substring(0, TrackEventConstraints.MAX_PROPERTY_VALUE_LEN)
                    } else {
                        rawValue
                    }
                    // L6 — redact PII patterns inside value strings for keys
                    // that aren't on the explicit PII_KEYS strip-list.
                    // Without this, a search-query event like
                    // `track('search', { query: 'Анна Петровна anna@x.com 79161234567' })`
                    // persists real PII even though `query` isn't a PII key.
                    redactPiiPatterns(truncatedValue)
                }
                else -> rawValue
            }
            result[key] = value
        }
        if (stripped.isNotEmpty()) log.warn("Stripped PII keys from analytics event: {}", stripped)
        if (truncated.isNotEmpty()) log.warn("Truncated oversized analytics fields: {}", truncated)
        return result.ifEmpty { null }
    }

    /**
     * L6 — Redact obvious PII patterns inside value strings before persisting
     * to `analytics_events.properties`. Conservative: only redacts patterns
     * that are unambiguously PII (email, RU/international phone, long digit
     * runs that match card / passport shapes). Free-form text is preserved
     * so that `query: 'haircut near me'` is still a useful analytics signal.
     *
     * Email: standard local@domain.tld pattern.
     * Phone: 10-16 contiguous digits (after stripping separators) → covers
     *        RU mobile `+7 (916) 123-45-67`, INT `+1-555-...`, plain
     *        `89161234567`. Below 10 digits = could be product IDs / years.
     * 152-ФЗ minimisation: better to lose some analytics signal than to
     * persist user PII without consent. Counters track redaction rate for
     * dashboard.
     */
    private fun redactPiiPatterns(value: String): String {
        var result = value
        if (EMAIL_REGEX.containsMatchIn(result)) {
            result = EMAIL_REGEX.replace(result, "[redacted-email]")
            meterRegistry.counter(MetricNames.ANALYTICS_PII_REDACTED, "kind", "email").increment()
        }
        // Strip phone-shape sequences (≥10 digits ignoring +(), -. and whitespace).
        if (PHONE_REGEX.containsMatchIn(result)) {
            result = PHONE_REGEX.replace(result, "[redacted-phone]")
            meterRegistry.counter(MetricNames.ANALYTICS_PII_REDACTED, "kind", "phone").increment()
        }
        return result
    }

    companion object {
        // L6 — email + phone regex used by redactPiiPatterns. Defensive,
        // not exhaustive: covers the common shapes that show up in RU+EN
        // search queries.
        private val EMAIL_REGEX = Regex("""\b[\w._%+-]+@[\w.-]+\.[A-Za-z]{2,}\b""")
        // Phone: optional + and grouping, then 10-15 actual digits. The
        // `(?:[\s().-]?\d){10,15}` lets us match formatted RU/INT numbers
        // without over-matching e.g. "covid-19" or order IDs <10 digits.
        private val PHONE_REGEX = Regex("""\+?(?:[\s().-]?\d){10,15}""")

        private val PII_KEYS = setOf(
            "email", "mail", "email_address",
            "phone", "telephone", "tel", "phone_number",
            "password", "passwd", "secret", "token",
            "ssn", "passport", "inn",
            "card_number", "card", "cvv", "cvc",
            "first_name", "last_name", "surname", "full_name",
            "firstname", "lastname",
            // S-BE-MED: name/имя/username/login were missing from the strip-list,
            // so a frontend `track('event', { name: 'Иван' })` would persist real
            // user names into analytics_events. The display-name properties are
            // never required for product analytics.
            "name", "имя", "username", "user_name", "login", "display_name",
            "address", "zip", "postal_code",
        )
    }
}
