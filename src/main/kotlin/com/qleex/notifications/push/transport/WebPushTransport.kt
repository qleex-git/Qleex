package com.qleex.notifications.push.transport

import com.interaso.webpush.WebPushService
import com.interaso.webpush.WebPushStatusException
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.VapidKeyService
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.WebPushPayloadMapper
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

@Component
@ConditionalOnProperty("app.push.web.enabled", havingValue = "true")
class WebPushTransport(
    private val vapidKeyService: VapidKeyService,
    private val properties: WebPushProperties,
    private val payloadMapper: WebPushPayloadMapper,
) : PushTransport {

    private val log = LoggerFactory.getLogger(WebPushTransport::class.java)

    private val pushService: WebPushService by lazy {
        val vapidKeys = requireNotNull(vapidKeyService.vapidKeys) {
            "app.push.web.enabled=true but VAPID keys are missing or invalid"
        }
        WebPushService(subject = properties.web.subject, vapidKeys = vapidKeys)
    }

    override fun supports(platform: PushPlatform, provider: PushProvider): Boolean =
        platform == PushPlatform.WEB && provider == PushProvider.WEB_PUSH

    override fun send(endpoint: PushEndpoint, payload: PushPayload, ttlSeconds: Int): PushTransportResult {
        val p256dh = endpoint.p256dh ?: return PushTransportResult.Failed(
            statusCode = 0,
            failureClass = FailureClass.PERMANENT,
            message = "Missing p256dh key",
        )
        val auth = endpoint.authSecret ?: return PushTransportResult.Failed(
            statusCode = 0,
            failureClass = FailureClass.PERMANENT,
            message = "Missing auth secret",
        )

        return try {
            // Inside the try: toJson() can throw on a >4KB payload
            // (require in WebPushPayloadMapper) — keep it a per-endpoint failure,
            // not an uncaught throw that aborts the orchestrator's whole fan-out.
            val json = payloadMapper.toJson(payload)
            pushService.send(
                payload = json,
                endpoint = endpoint.endpoint,
                p256dh = p256dh,
                auth = auth,
                ttl = ttlSeconds,
            )
            PushTransportResult.Success()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            val statusCode = extractStatusCode(e)
            val failureClass = classifyError(statusCode, e)
            log.warn("push.transport.failed: endpoint={}, status={}, error={}", endpoint.id, statusCode, e.message)
            PushTransportResult.Failed(
                statusCode = statusCode,
                failureClass = failureClass,
                message = e.message ?: "Unknown error",
            )
        }
    }

    /**
     * F54: Prefer the typed status from [WebPushStatusException]. The
     * earlier regex `(\d{3})` was brittle — endpoint URLs (`fcm/send/...`)
     * or numeric content in the message could be mistaken for an HTTP
     * status. We still walk the cause chain since the library wraps the
     * underlying transport call. If no typed status is reachable, fall
     * back to a final regex sweep so we degrade gracefully rather than
     * losing all classification signal.
     */
    private fun extractStatusCode(e: Throwable): Int {
        var current: Throwable? = e
        var hops = 0
        while (current != null && hops < 8) {
            if (current is WebPushStatusException) return current.statusCode
            current = current.cause
            hops += 1
        }
        val message = e.message ?: return 0
        return Regex("\\b(\\d{3})\\b").find(message)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    private fun classifyError(statusCode: Int, e: Exception): FailureClass = when {
        statusCode == 410 -> FailureClass.INVALID_RECIPIENT
        statusCode == 404 -> FailureClass.INVALID_RECIPIENT
        statusCode == 429 -> FailureClass.RATE_LIMITED
        statusCode in 400..499 -> FailureClass.PERMANENT
        statusCode in 500..599 -> FailureClass.TRANSIENT
        e.message?.contains("timeout", ignoreCase = true) == true -> FailureClass.TRANSIENT
        else -> FailureClass.TRANSIENT
    }
}
