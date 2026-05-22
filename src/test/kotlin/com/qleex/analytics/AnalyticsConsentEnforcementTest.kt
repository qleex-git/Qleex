package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.entity.AnalyticsEvent
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.telemetry.MetricNames
import com.qleex.consent.ConsentProperties
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AnalyticsConsentEnforcementTest {

    @Mock lateinit var analyticsEventRepository: AnalyticsEventRepository

    @Mock lateinit var eventValidator: com.qleex.analytics.catalog.EventValidator

    @Mock lateinit var consentService: ConsentService

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val reducer = AnalyticsEventReducer()
    private val clock: java.time.Clock = java.time.Clock.fixed(
        java.time.Instant.parse("2026-05-21T12:00:00Z"),
        java.time.ZoneOffset.UTC,
    )

    private lateinit var service: AnalyticsEventService

    private val userId = UUID.randomUUID()
    private val deviceId = "test-device"

    private fun makeService(enforce: Boolean) {
        val props = ConsentProperties(enabled = true, policyVersion = 1, enforceOnAnalytics = enforce)
        service = AnalyticsEventService(
            analyticsEventRepository, objectMapper, eventValidator, meterRegistry,
            consentService, props, reducer, clock,
        )
    }

    private fun sampleEvents() = listOf(
        TrackEventDto(eventName = "page_view", sessionId = "s1", pageUrl = "/masters?q=test",
            referrer = "https://google.com/search?q=qleex", timestamp = 1705312245123L),
    )

    @BeforeEach
    fun setUp() {
        makeService(enforce = true)
    }

    @Test
    fun `enforceOnAnalytics false bypasses consent gate`() {
        makeService(enforce = false)
        service.trackEvents(sampleEvents(), userId, deviceId, "1.2.3.4", "Chrome")
        verify(analyticsEventRepository).saveAll(any<List<AnalyticsEvent>>())
        verify(consentService, never()).getEffectiveAnalyticsMode(any(), any())
    }

    @Test
    fun `mode OFF drops events and increments counter`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, deviceId)).thenReturn(AnalyticsConsentMode.OFF)
        service.trackEvents(sampleEvents(), userId, deviceId, "1.2.3.4", "Chrome")
        verify(analyticsEventRepository, never()).saveAll(any<List<AnalyticsEvent>>())
        assertEquals(1.0, meterRegistry.counter(MetricNames.CONSENT_EVENTS_DROPPED).count())
    }

    @Test
    fun `mode REDUCED stores with null userId IP UA and reduced fields`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, deviceId)).thenReturn(AnalyticsConsentMode.REDUCED)
        service.trackEvents(sampleEvents(), userId, deviceId, "1.2.3.4", "Chrome")

        val captor = argumentCaptor<List<AnalyticsEvent>>()
        verify(analyticsEventRepository).saveAll(captor.capture())
        val saved = captor.firstValue.first()

        // userId, IP, UA stripped at storeEvents level
        assertEquals(null, saved.userId)
        assertEquals(null, saved.ipAddress)
        assertEquals(null, saved.userAgent)
        // sessionId stripped by reducer
        assertEquals(null, saved.sessionId)
        // pageUrl: query stripped
        assertEquals("/masters", saved.pageUrl)
        // referrer: origin only
        assertEquals("https://google.com", saved.referrer)
        assertEquals(1.0, meterRegistry.counter(MetricNames.CONSENT_EVENTS_REDUCED).count())
    }

    @Test
    fun `mode FULL stores with original data`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, deviceId)).thenReturn(AnalyticsConsentMode.FULL)
        service.trackEvents(sampleEvents(), userId, deviceId, "1.2.3.4", "Chrome")

        val captor = argumentCaptor<List<AnalyticsEvent>>()
        verify(analyticsEventRepository).saveAll(captor.capture())
        val saved = captor.firstValue.first()

        assertEquals(userId, saved.userId)
        assertEquals("1.2.3.4", saved.ipAddress)
        assertEquals("Chrome", saved.userAgent)
        assertEquals("s1", saved.sessionId)
        assertEquals("/masters?q=test", saved.pageUrl)
        assertEquals(1.0, meterRegistry.counter(MetricNames.CONSENT_EVENTS_FULL).count())
    }

    @Test
    fun `missing deviceId on public increments device_id_missing counter independently`() {
        whenever(consentService.getEffectiveAnalyticsMode(null, null)).thenReturn(AnalyticsConsentMode.OFF)
        service.trackEvents(sampleEvents(), userId = null, deviceId = null, ipAddress = "1.2.3.4", userAgent = "Chrome")
        assertEquals(1.0, meterRegistry.counter(MetricNames.CONSENT_DEVICE_ID_MISSING).count())
    }

    @Test
    fun `authenticated with no consent row returns OFF`() {
        whenever(consentService.getEffectiveAnalyticsMode(userId, deviceId)).thenReturn(AnalyticsConsentMode.OFF)
        service.trackEvents(sampleEvents(), userId, deviceId, "1.2.3.4", "Chrome")
        verify(analyticsEventRepository, never()).saveAll(any<List<AnalyticsEvent>>())
    }

    @Test
    fun `empty events list is no-op`() {
        service.trackEvents(emptyList(), userId, deviceId, "1.2.3.4", "Chrome")
        verify(analyticsEventRepository, never()).saveAll(any<List<AnalyticsEvent>>())
        verify(consentService, never()).getEffectiveAnalyticsMode(any(), any())
    }
}
