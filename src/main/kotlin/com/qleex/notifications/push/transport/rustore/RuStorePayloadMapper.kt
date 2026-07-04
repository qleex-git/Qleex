package com.qleex.notifications.push.transport.rustore

import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Maps the domain [PushPayload] to a RuStore Push `{"message": …}` body for a single device
 * token. RuStore's send API is FCM-v1-compatible (`notification` + `android` + string `data`), so
 * the shape mirrors [com.qleex.notifications.push.transport.fcm.FcmPayloadMapper]. Kept separate so
 * the two transports stay independent if RuStore's format diverges. 4 KB cap; `notification` is
 * always present (RuStore requires it when `data` is present).
 */
@Component
class RuStorePayloadMapper(private val objectMapper: ObjectMapper) {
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
                    payload.imageUrl?.let { put("image", it) }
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
                },
            )
        }
        val json = objectMapper.writeValueAsString(mapOf("message" to message))
        require(json.toByteArray().size <= MAX_PAYLOAD_BYTES) {
            "RuStore payload exceeds $MAX_PAYLOAD_BYTES bytes"
        }
        return json
    }
}
