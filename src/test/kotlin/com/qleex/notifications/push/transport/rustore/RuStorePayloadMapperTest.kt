package com.qleex.notifications.push.transport.rustore

import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper

class RuStorePayloadMapperTest {
    private val objectMapper = ObjectMapper()
    private val mapper = RuStorePayloadMapper(objectMapper)

    @Test
    fun `maps to a message with token, notification (with image) and string data`() {
        val json = mapper.toJson(
            PushPayload(
                title = "Запись подтверждена",
                body = "Завтра в 15:00",
                imageUrl = "https://cdn.qleex.com/x.png",
                collapseKey = "booking-1",
                navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/bookings?open=1"),
            ),
            deviceToken = "rustore-token",
            ttlSeconds = 3600,
        )

        val message = objectMapper.readValue(json, Map::class.java)["message"] as Map<*, *>
        assertEquals("rustore-token", message["token"])

        val notification = message["notification"] as Map<*, *>
        assertEquals("Запись подтверждена", notification["title"])
        assertEquals("Завтра в 15:00", notification["body"])
        assertEquals("https://cdn.qleex.com/x.png", notification["image"])

        val android = message["android"] as Map<*, *>
        assertEquals("booking-1", android["collapse_key"])
        assertEquals("3600s", android["ttl"])

        val data = message["data"] as Map<*, *>
        assertEquals("/bookings?open=1", data["url"])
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
