package com.qleex.notifications.push.transport.apns

import com.qleex.notifications.push.payload.PushPayload
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Maps the domain [PushPayload] to an APNs JSON payload: the reserved `aps` dictionary
 * (alert title/body, sound, mutable-content) plus our custom `data` for in-app navigation.
 * APNs caps an alert payload at 4 KB.
 *
 * Note: [PushPayload.badge] is a Web Push badge *icon URL*, not an APNs badge *count*, so
 * it is deliberately not mapped to the `aps.badge` integer.
 */
@Component
class ApnsPayloadMapper(private val objectMapper: ObjectMapper) {
    companion object {
        private const val MAX_PAYLOAD_BYTES = 4096
    }

    fun toJson(payload: PushPayload): String {
        val aps = buildMap<String, Any> {
            put(
                "alert",
                buildMap {
                    put("title", payload.title)
                    put("body", payload.body)
                },
            )
            put("sound", "default")
            put("mutable-content", 1)
        }
        val root = buildMap<String, Any> {
            put("aps", aps)
            put(
                "data",
                buildMap {
                    put("url", payload.navigation.webUrl)
                    put("entityType", payload.navigation.entityType)
                    payload.navigation.entityId?.let { put("entityId", it) }
                    payload.imageUrl?.let { put("image", it) }
                },
            )
        }
        val json = objectMapper.writeValueAsString(root)
        require(json.toByteArray().size <= MAX_PAYLOAD_BYTES) {
            "APNs payload exceeds $MAX_PAYLOAD_BYTES bytes"
        }
        return json
    }
}
