package com.qleex.notifications.push.payload

import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper

@Component
class WebPushPayloadMapper(private val objectMapper: ObjectMapper) {

    companion object {
        private const val MAX_PAYLOAD_BYTES = 4000
        private const val DEFAULT_ICON = "/icons/icon-192x192.png"
        private const val DEFAULT_BADGE = "/icons/badge-72x72.png"
    }

    fun toJson(payload: PushPayload): String {
        val map = buildMap<String, Any> {
            put("title", payload.title)
            put("body", payload.body)
            put("icon", payload.icon ?: DEFAULT_ICON)
            put("badge", payload.badge ?: DEFAULT_BADGE)
            put("tag", payload.collapseKey)
            put("renotify", true)
            put("data", buildMap {
                put("url", payload.navigation.webUrl)
                put("entityType", payload.navigation.entityType)
                payload.navigation.entityId?.let { put("entityId", it) }
            })
            payload.imageUrl?.let { put("image", it) }
            // Unread count for the browser Badging API (service worker reads `unread`).
            payload.unread?.let { put("unread", it) }
        }

        val json = objectMapper.writeValueAsString(map)
        require(json.toByteArray().size <= MAX_PAYLOAD_BYTES) {
            "Push payload exceeds ${MAX_PAYLOAD_BYTES} bytes limit"
        }
        return json
    }
}
