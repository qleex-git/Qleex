package com.qleex.analytics.catalog

import com.qleex.analytics.dto.TrackEventDto
import com.qleex.analytics.telemetry.MetricNames
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class EventValidatorTest {

    private lateinit var registry: SimpleMeterRegistry
    private lateinit var validator: EventValidator

    @BeforeEach
    fun setUp() {
        registry = SimpleMeterRegistry()
        validator = EventValidator(registry)
    }

    @Test
    fun `known event with required props passes silently`() {
        val event = TrackEventDto(
            eventName = "auth_success",
            properties = mapOf("mode" to "phone"),
        )
        validator.validate(event)

        assertEquals(0.0, registry.find(MetricNames.ANALYTICS_EVENT_UNKNOWN).counter()?.count() ?: 0.0)
        assertNull(registry.find(MetricNames.ANALYTICS_EVENT_MISSING_PROP).counter())
    }

    @Test
    fun `unknown event increments unknown counter`() {
        val event = TrackEventDto(eventName = "totally_unknown_event_xyz")
        validator.validate(event)

        val counter = registry.find(MetricNames.ANALYTICS_EVENT_UNKNOWN).counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `known name but wrong version increments version_mismatch counter`() {
        val event = TrackEventDto(eventName = "auth_success", eventVersion = 999)
        validator.validate(event)

        val counter = registry.find("qleex.analytics.event.version_mismatch")
            .tag("event", "auth_success")
            .tag("version", "999")
            .counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `missing required props increments missing_prop counter`() {
        val event = TrackEventDto(
            eventName = "auth_success",
            properties = mapOf("irrelevant" to "value"),
        )
        validator.validate(event)

        val counter = registry.find(MetricNames.ANALYTICS_EVENT_MISSING_PROP)
            .tag("event", "auth_success")
            .counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `null properties triggers missing prop for events with required props`() {
        val event = TrackEventDto(eventName = "booking_started")
        validator.validate(event)

        val counter = registry.find(MetricNames.ANALYTICS_EVENT_MISSING_PROP)
            .tag("event", "booking_started")
            .counter()
        assertNotNull(counter)
    }

    @Test
    fun `validator never throws on any input`() {
        assertDoesNotThrow { validator.validate(TrackEventDto(eventName = "")) }
        assertDoesNotThrow { validator.validate(TrackEventDto(eventName = "unknown")) }
        assertDoesNotThrow { validator.validate(TrackEventDto(eventName = "auth_success", eventVersion = -1)) }
        assertDoesNotThrow { validator.validate(TrackEventDto(eventName = "auth_success", properties = emptyMap())) }
    }
}
