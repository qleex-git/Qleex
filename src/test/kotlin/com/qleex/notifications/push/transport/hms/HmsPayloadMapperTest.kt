package com.qleex.notifications.push.transport.hms

import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper

class HmsPayloadMapperTest {
    private val objectMapper = ObjectMapper()
    private val mapper = HmsPayloadMapper(objectMapper)

    @Test
    fun `maps to validate_only plus message with notification, array token and string data`() {
        val json = mapper.toJson(
            PushPayload(
                title = "T", body = "B", collapseKey = "booking-1",
                navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/bookings?open=1"),
            ),
            deviceToken = "hms-token",
            ttlSeconds = 3600,
        )

        val root = objectMapper.readValue(json, Map::class.java)
        assertEquals(false, root["validate_only"])

        val message = root["message"] as Map<*, *>
        val notification = message["notification"] as Map<*, *>
        assertEquals("T", notification["title"])
        assertEquals("B", notification["body"])
        assertEquals(listOf("hms-token"), message["token"])
        assertEquals("3600s", (message["android"] as Map<*, *>)["ttl"])

        // data is a JSON *string*, not an object (HMS quirk)
        val data = objectMapper.readValue(message["data"] as String, Map::class.java)
        assertEquals("/bookings?open=1", data["url"])
        assertEquals("BOOKING", data["entityType"])
        assertEquals("1", data["entityId"])
    }

    @Test
    fun `rejects an oversized payload`() {
        val huge = "x".repeat(5000)
        assertThrows<IllegalArgumentException> {
            mapper.toJson(
                PushPayload(
                    title = huge, body = huge, collapseKey = "c",
                    navigation = PushNavigation(entityType = "B", entityId = null, webUrl = "/x"),
                ),
                deviceToken = "t",
                ttlSeconds = 60,
            )
        }
    }
}
