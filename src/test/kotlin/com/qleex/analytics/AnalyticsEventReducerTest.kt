package com.qleex.analytics

import com.qleex.analytics.dto.TrackEventDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AnalyticsEventReducerTest {

    private val reducer = AnalyticsEventReducer()

    @Test
    fun `strips sessionId to null`() {
        val dto = TrackEventDto(eventName = "page_view", sessionId = "sess-123")
        val result = reducer.reduce(dto)
        assertNull(result.sessionId)
    }

    @Test
    fun `strips pageUrl query`() {
        val dto = TrackEventDto(eventName = "page_view", pageUrl = "/masters?q=test&city=msk")
        val result = reducer.reduce(dto)
        assertEquals("/masters", result.pageUrl)
    }

    @Test
    fun `preserves pageUrl without query`() {
        val dto = TrackEventDto(eventName = "page_view", pageUrl = "/masters/profile")
        val result = reducer.reduce(dto)
        assertEquals("/masters/profile", result.pageUrl)
    }

    @Test
    fun `strips referrer to origin`() {
        val dto = TrackEventDto(eventName = "page_view", referrer = "https://google.com/search?q=qleex")
        val result = reducer.reduce(dto)
        assertEquals("https://google.com", result.referrer)
    }

    @Test
    fun `malformed referrer returns null not throw`() {
        val dto = TrackEventDto(eventName = "page_view", referrer = "not a valid url at all")
        val result = reducer.reduce(dto)
        assertNull(result.referrer)
    }

    @Test
    fun `null referrer stays null`() {
        val dto = TrackEventDto(eventName = "page_view", referrer = null)
        val result = reducer.reduce(dto)
        assertNull(result.referrer)
    }

    @Test
    fun `timestamp truncated to hour boundary`() {
        // 2024-01-15T10:30:45.123Z → 2024-01-15T10:00:00.000Z
        val ts = 1705312245123L // some arbitrary millis
        val hourMs = 3_600_000L
        val expected = ts - (ts % hourMs)

        val dto = TrackEventDto(eventName = "click", timestamp = ts)
        val result = reducer.reduce(dto)
        assertEquals(expected, result.timestamp)
        assertEquals(0L, result.timestamp!! % hourMs)
    }

    @Test
    fun `null timestamp stays null`() {
        val dto = TrackEventDto(eventName = "click", timestamp = null)
        val result = reducer.reduce(dto)
        assertNull(result.timestamp)
    }

    @Test
    fun `preserves non-reduced fields`() {
        val dto = TrackEventDto(
            eventName = "page_view",
            deviceType = "mobile",
            platform = "web",
            eventVersion = 2,
            properties = mapOf("action" to "click"),
        )
        val result = reducer.reduce(dto)
        assertEquals("page_view", result.eventName)
        assertEquals("mobile", result.deviceType)
        assertEquals("web", result.platform)
        assertEquals(2, result.eventVersion)
        assertEquals(mapOf("action" to "click"), result.properties)
    }
}
