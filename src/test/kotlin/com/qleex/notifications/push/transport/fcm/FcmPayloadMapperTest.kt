package com.qleex.notifications.push.transport.fcm

import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper

class FcmPayloadMapperTest {
    private val objectMapper = ObjectMapper()
    private val mapper = FcmPayloadMapper(objectMapper)

    @Test
    fun `maps to an fcm v1 message with token, notification, android and string data`() {
        val json = mapper.toJson(
            PushPayload(
                title = "Запись подтверждена",
                body = "Завтра в 15:00",
                priority = PushPriority.HIGH,
                collapseKey = "booking-1",
                navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/bookings?open=1"),
            ),
            deviceToken = "device-token-xyz",
            ttlSeconds = 3600,
        )

        val message = objectMapper.readValue(json, Map::class.java)["message"] as Map<*, *>
        assertEquals("device-token-xyz", message["token"])

        val notification = message["notification"] as Map<*, *>
        assertEquals("Запись подтверждена", notification["title"])
        assertEquals("Завтра в 15:00", notification["body"])

        val android = message["android"] as Map<*, *>
        assertEquals("HIGH", android["priority"])
        assertEquals("booking-1", android["collapse_key"])
        assertEquals("3600s", android["ttl"])

        val data = message["data"] as Map<*, *>
        assertEquals("/bookings?open=1", data["url"])
        assertEquals("BOOKING", data["entityType"])
        assertEquals("1", data["entityId"])
    }

    @Test
    fun `defaults priority to NORMAL`() {
        val json = mapper.toJson(
            PushPayload(
                title = "T", body = "B", collapseKey = "c",
                navigation = PushNavigation(entityType = "B", entityId = null, webUrl = "/x"),
            ),
            deviceToken = "t",
            ttlSeconds = 60,
        )
        val android = (objectMapper.readValue(json, Map::class.java)["message"] as Map<*, *>)["android"] as Map<*, *>
        assertEquals("NORMAL", android["priority"])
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
