package com.qleex.notifications.push.transport.hms

import com.qleex.notifications.push.payload.PushPayload
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

/**
 * Maps the domain [PushPayload] to a Huawei Push Kit `messages:send` body for a single device
 * token. Note HMS quirks vs FCM: `message.token` is an ARRAY, `message.data` is a JSON STRING (not
 * an object), and `android.collapse_key` is an integer — so we omit collapse_key and carry
 * navigation as a serialized `data` string. 4 KB cap.
 */
@Component
class HmsPayloadMapper(private val objectMapper: ObjectMapper) {
    companion object {
        private const val MAX_PAYLOAD_BYTES = 4096
    }

    fun toJson(payload: PushPayload, deviceToken: String, ttlSeconds: Int): String {
        val dataString = objectMapper.writeValueAsString(
            buildMap {
                put("url", payload.navigation.webUrl)
                put("entityType", payload.navigation.entityType)
                payload.navigation.entityId?.let { put("entityId", it) }
                payload.imageUrl?.let { put("image", it) }
            },
        )
        val message = buildMap<String, Any> {
            put(
                "notification",
                buildMap {
                    put("title", payload.title)
                    put("body", payload.body)
                },
            )
            put("android", buildMap { put("ttl", "${ttlSeconds}s") })
            put("data", dataString)
            put("token", listOf(deviceToken))
        }
        val json = objectMapper.writeValueAsString(mapOf("validate_only" to false, "message" to message))
        require(json.toByteArray().size <= MAX_PAYLOAD_BYTES) {
            "HMS payload exceeds $MAX_PAYLOAD_BYTES bytes"
        }
        return json
    }
}
