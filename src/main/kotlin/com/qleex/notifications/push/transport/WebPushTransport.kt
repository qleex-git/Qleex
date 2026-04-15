package com.qleex.notifications.push.transport

import com.interaso.webpush.VapidKeys
import com.interaso.webpush.WebPushService
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

@Component
@ConditionalOnProperty("app.push.web.enabled", havingValue = "true")
class WebPushTransport(
    private val properties: WebPushProperties,
) : PushTransport {

    private val log = LoggerFactory.getLogger(WebPushTransport::class.java)

    private val pushService: WebPushService by lazy {
        val vapidKeys = VapidKeys.create(properties.web.publicKey, properties.web.privateKey)
        WebPushService(subject = properties.web.subject, vapidKeys = vapidKeys)
    }

    override fun supports(platform: PushPlatform): Boolean = platform == PushPlatform.WEB

    override fun send(endpoint: PushEndpoint, payload: String, ttlSeconds: Int): PushTransportResult {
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
            pushService.send(
                payload = payload,
                endpoint = endpoint.endpoint,
                p256dh = p256dh,
                auth = auth,
                ttl = ttlSeconds,
            )
            PushTransportResult.Success()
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

    private fun extractStatusCode(e: Exception): Int {
        val message = e.message ?: return 0
        val match = Regex("(\\d{3})").find(message)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 0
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
