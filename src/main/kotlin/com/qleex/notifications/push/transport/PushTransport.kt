package com.qleex.notifications.push.transport

import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform

interface PushTransport {
    fun send(endpoint: PushEndpoint, payload: String, ttlSeconds: Int): PushTransportResult
    fun supports(platform: PushPlatform): Boolean
}
