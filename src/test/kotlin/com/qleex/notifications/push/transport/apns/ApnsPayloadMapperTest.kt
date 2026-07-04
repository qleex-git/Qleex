package com.qleex.notifications.push.transport.apns

import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.ObjectMapper

class ApnsPayloadMapperTest {
    private val objectMapper = ObjectMapper()
    private val mapper = ApnsPayloadMapper(objectMapper)

    @Test
    fun `maps payload to aps alert plus navigation data`() {
        val json = mapper.toJson(
            PushPayload(
                title = "Запись подтверждена",
                body = "Завтра в 15:00",
                imageUrl = "https://cdn.qleex.com/x.png",
                collapseKey = "booking-1",
                navigation = PushNavigation(entityType = "BOOKING", entityId = "1", webUrl = "/bookings?open=1"),
            ),
        )

        val root = objectMapper.readValue(json, Map::class.java)
        val aps = root["aps"] as Map<*, *>
        val alert = aps["alert"] as Map<*, *>
        assertEquals("Запись подтверждена", alert["title"])
        assertEquals("Завтра в 15:00", alert["body"])
        assertEquals("default", aps["sound"])
        assertEquals(1, aps["mutable-content"])

        val data = root["data"] as Map<*, *>
        assertEquals("/bookings?open=1", data["url"])
        assertEquals("BOOKING", data["entityType"])
        assertEquals("1", data["entityId"])
        assertEquals("https://cdn.qleex.com/x.png", data["image"])
    }

    @Test
    fun `does not emit an aps badge (Web Push badge is an icon url, not an apns count)`() {
        val json = mapper.toJson(
            PushPayload(
                title = "T",
                body = "B",
                badge = "/icons/badge.png",
                collapseKey = "c",
                navigation = PushNavigation(entityType = "BOOKING", entityId = null, webUrl = "/x"),
            ),
        )
        val aps = objectMapper.readValue(json, Map::class.java)["aps"] as Map<*, *>
        assertEquals(false, aps.containsKey("badge"))
    }

    @Test
    fun `rejects an oversized payload`() {
        val huge = "x".repeat(5000)
        assertThrows<IllegalArgumentException> {
            mapper.toJson(
                PushPayload(
                    title = huge,
                    body = huge,
                    collapseKey = "c",
                    navigation = PushNavigation(entityType = "B", entityId = null, webUrl = "/x"),
                ),
            )
        }
    }
}
