package com.qleex.notifications.push.payload

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper

class WebPushPayloadMapperTest {

    private val mapper = WebPushPayloadMapper(ObjectMapper())

    @Test
    fun `output has correct JSON structure`() {
        val payload = PushPayload(
            title = "Новая запись",
            body = "Стрижка, 20.03 10:00",
            collapseKey = "booking-123",
            navigation = PushNavigation(
                entityType = "BOOKING",
                entityId = "abc-123",
                webUrl = "/bookings?open=abc-123",
            ),
        )

        val json = mapper.toJson(payload)
        val objectMapper = ObjectMapper()
        val tree = objectMapper.readTree(json)

        assertEquals("Новая запись", tree["title"].asText())
        assertEquals("Стрижка, 20.03 10:00", tree["body"].asText())
        assertEquals("/icons/icon-192x192.png", tree["icon"].asText())
        assertEquals("/icons/badge-72x72.png", tree["badge"].asText())
        assertEquals("booking-123", tree["tag"].asText())
        assertTrue(tree["renotify"].asBoolean())
        assertEquals("/bookings?open=abc-123", tree["data"]["url"].asText())
        assertEquals("BOOKING", tree["data"]["entityType"].asText())
        assertEquals("abc-123", tree["data"]["entityId"].asText())
    }

    @Test
    fun `output is under 4000 bytes`() {
        val payload = PushPayload(
            title = "Т".repeat(100),
            body = "Б".repeat(500),
            collapseKey = "booking-123",
            navigation = PushNavigation(entityType = "BOOKING", entityId = "123", webUrl = "/bookings"),
        )

        val json = mapper.toJson(payload)
        assertTrue(json.toByteArray().size <= 4000, "Payload should be under 4000 bytes")
    }

    @Test
    fun `rejects payload exceeding 4000 bytes`() {
        val payload = PushPayload(
            title = "X".repeat(2000),
            body = "Y".repeat(2000),
            collapseKey = "test",
            navigation = PushNavigation(entityType = "BOOKING", entityId = "123", webUrl = "/bookings"),
        )

        assertThrows<IllegalArgumentException> {
            mapper.toJson(payload)
        }
    }

    @Test
    fun `entityId is omitted from data when null`() {
        val payload = PushPayload(
            title = "Test",
            body = "Body",
            collapseKey = "test",
            navigation = PushNavigation(entityType = "BOOKING", entityId = null, webUrl = "/"),
        )

        val json = mapper.toJson(payload)
        val tree = ObjectMapper().readTree(json)
        assertFalse(tree["data"].has("entityId"))
    }
}
