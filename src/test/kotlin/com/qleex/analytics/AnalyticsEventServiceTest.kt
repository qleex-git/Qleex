package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.entity.AnalyticsEvent
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.consent.ConsentProperties
import com.qleex.consent.ConsentService
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AnalyticsEventServiceTest {

    @Mock lateinit var analyticsEventRepository: AnalyticsEventRepository

    @Mock lateinit var eventValidator: com.qleex.analytics.catalog.EventValidator

    @Mock lateinit var consentService: ConsentService

    private val objectMapper = ObjectMapper()
    private val meterRegistry = io.micrometer.core.instrument.simple.SimpleMeterRegistry()
    private val reducer = AnalyticsEventReducer()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-21T12:00:00Z"), ZoneOffset.UTC)

    // enforceOnAnalytics=false: existing tests bypass consent gate
    private val consentProperties = ConsentProperties(enabled = true, policyVersion = 1, enforceOnAnalytics = false)

    private lateinit var service: AnalyticsEventService

    @BeforeEach
    fun setUp() {
        service = AnalyticsEventService(
            analyticsEventRepository, objectMapper, eventValidator, meterRegistry,
            consentService, consentProperties, reducer, clock,
        )
    }

    @Test
    fun `trackEvents saves all events`() {
        val events = listOf(
            TrackEventDto(eventName = "page_view", sessionId = "sess1", pageUrl = "/masters"),
            TrackEventDto(eventName = "booking_start", sessionId = "sess1"),
        )

        service.trackEvents(events, userId = UUID.randomUUID(), deviceId = "d1", ipAddress = "1.2.3.4", userAgent = "Chrome")

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> { size == 2 })
    }

    @Test
    fun `trackEvents maps fields correctly`() {
        val userId = UUID.randomUUID()
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                sessionId = "sess1",
                pageUrl = "/masters",
                referrer = "https://google.com",
                deviceType = "mobile",
                platform = "tg_mini_app",
                properties = mapOf("key" to "value"),
            ),
        )

        service.trackEvents(events, userId, "d1", "1.2.3.4", "Chrome")

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val e = first()
            e.eventName == "page_view" &&
                e.userId == userId &&
                e.sessionId == "sess1" &&
                e.pageUrl == "/masters" &&
                e.referrer == "https://google.com" &&
                e.deviceType == "mobile" &&
                e.platform == "tg_mini_app" &&
                e.ipAddress == "1.2.3.4" &&
                e.userAgent == "Chrome" &&
                e.properties != null && e.properties!!.contains("value")
        })
    }

    @Test
    fun `trackEvents handles null userId and metadata`() {
        val events = listOf(TrackEventDto(eventName = "page_view"))

        service.trackEvents(events, userId = null, deviceId = null, ipAddress = null, userAgent = null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val e = first()
            e.userId == null && e.properties == null && e.ipAddress == null
        })
    }

    @Test
    fun `trackEvents uses custom timestamp when provided`() {
        val ts = 1700000000000L
        val events = listOf(TrackEventDto(eventName = "click", timestamp = ts))

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val e = first()
            e.createdAt.toEpochMilli() == ts
        })
    }

    @Test
    fun `trackEvents uses injected clock when timestamp is null`() {
        // Wave 2a + Wave 5 — AnalyticsEventService takes an injected Clock
        // (M6). Test now pins `createdAt == clock.instant()` deterministically
        // rather than against System.currentTimeMillis() (which used to work
        // before Clock injection but now lies in the past relative to the
        // fixed test clock at 2026-05-21T12:00:00Z).
        val events = listOf(TrackEventDto(eventName = "click"))
        val expectedInstant = clock.instant()

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val e = first()
            e.createdAt == expectedInstant
        })
    }

    @Test
    fun `trackEvents handles empty event list`() {
        service.trackEvents(emptyList(), null, null, null, null)

        verify(analyticsEventRepository, never()).saveAll(any<List<AnalyticsEvent>>())
    }

    @Test
    fun `trackEvents strips PII keys from properties`() {
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                properties = mapOf("email" to "a@b.com", "page" to "home"),
            ),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties!!
            !props.contains("a@b.com") && props.contains("home")
        })
    }

    @Test
    fun `trackEvents strips PII keys case-insensitively`() {
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                properties = mapOf("Email" to "x@y", "PASSWORD" to "123", "action" to "click"),
            ),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties!!
            !props.contains("x@y") && !props.contains("123") && props.contains("click")
        })
    }

    @Test
    fun `trackEvents passes non-PII properties unchanged`() {
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                properties = mapOf("page" to "home", "action" to "click"),
            ),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties!!
            props.contains("home") && props.contains("click")
        })
    }

    @Test
    fun `trackEvents saves null properties when all keys are PII`() {
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                properties = mapOf("email" to "a@b", "phone" to "123"),
            ),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            first().properties == null
        })
    }

    @Test
    fun `trackEvents truncates oversized property values`() {
        val longValue = "x".repeat(1024)
        val events = listOf(
            TrackEventDto(
                eventName = "page_view",
                properties = mapOf("note" to longValue),
            ),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties ?: return@argThat false
            val truncatedValue = "x".repeat(512)
            props.contains(truncatedValue) && !props.contains(longValue)
        })
    }

    @Test
    fun `trackEvents caps properties to MAX_PROPERTY_ENTRIES`() {
        val over = (1..100).associate { "k$it" to "v$it" }
        val events = listOf(
            TrackEventDto(eventName = "page_view", properties = over),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties ?: return@argThat false
            // stored as JSON; count number of top-level keys by coarse substring match
            val kept = (1..100).count { props.contains("\"k$it\":") }
            kept == com.qleex.analytics.dto.TrackEventConstraints.MAX_PROPERTY_ENTRIES
        })
    }

    @Test
    fun `trackEvents truncates oversized property keys`() {
        val longKey = "k".repeat(200)
        val events = listOf(
            TrackEventDto(eventName = "page_view", properties = mapOf(longKey to "v")),
        )

        service.trackEvents(events, null, null, null, null)

        verify(analyticsEventRepository).saveAll(argThat<List<AnalyticsEvent>> {
            val props = first().properties ?: return@argThat false
            val truncatedKey = "k".repeat(64)
            props.contains("\"$truncatedKey\":") && !props.contains("\"$longKey\":")
        })
    }
}
