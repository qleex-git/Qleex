package com.qleex.notifications.push.transport.fcm

import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Maps the domain [PushPayload] to an FCM HTTP v1 `{"message": …}` body for a single device
 * token: `notification` (title/body), `android` (priority/collapse_key/ttl) and a string-valued
 * `data` map for in-app navigation. FCM caps a message at 4 KB and requires all `data` values to
 * be strings.
 */
@Component
class FcmPayloadMapper(private val objectMapper: ObjectMapper) {
    companion object {
        private const val MAX_PAYLOAD_BYTES = 4096
    }

    fun toJson(payload: PushPayload, deviceToken: String, ttlSeconds: Int): String {
        val message = buildMap<String, Any> {
            put("token", deviceToken)
            put(
                "notification",
                buildMap {
                    put("title", payload.title)
                    put("body", payload.body)
                },
            )
            put(
                "android",
                buildMap {
                    put("priority", if (payload.priority == PushPriority.HIGH) "HIGH" else "NORMAL")
                    put("collapse_key", payload.collapseKey)
                    put("ttl", "${ttlSeconds}s")
                },
            )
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
        val json = objectMapper.writeValueAsString(mapOf("message" to message))
        require(json.toByteArray().size <= MAX_PAYLOAD_BYTES) {
            "FCM payload exceeds $MAX_PAYLOAD_BYTES bytes"
        }
        return json
    }
}
