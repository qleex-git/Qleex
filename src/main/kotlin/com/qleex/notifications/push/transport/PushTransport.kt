package com.qleex.notifications.push.transport

import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushPayload

interface PushTransport {
    /**
     * Deliver [payload] to [endpoint]. The transport receives the domain [PushPayload] (not a
     * pre-serialized string) so each provider maps it to its own wire format — WebPush JSON, APNs
     * `aps`, FCM `message`, etc.
     */
    fun send(endpoint: PushEndpoint, payload: PushPayload, ttlSeconds: Int): PushTransportResult

    /**
     * True if this transport delivers to the given (platform, provider) pair. Both are matched
     * because a platform can have several providers — e.g. ANDROID → FCM / RUSTORE / HMS — and the
     * orchestrator must route each endpoint to the transport matching its stored provider, not just
     * its platform.
     */
    fun supports(platform: PushPlatform, provider: PushProvider): Boolean
}
