package com.qleex.notifications.push.transport.apns

import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.payload.PushPriority
import com.qleex.notifications.push.transport.BoundedBody
import com.qleex.notifications.push.transport.PushTransport
import com.qleex.notifications.push.transport.PushTransportResult
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Clock
import java.time.Duration

/**
 * APNs (Apple Push Notification service) transport — HTTP/2 + token (.p8) auth.
 * Active only when app.push.native.apns.enabled=true.
 *
 * The device token is [PushEndpoint.endpoint]. Responses are classified so the delivery
 * orchestrator can prune dead tokens (410 Unregistered / 400 BadDeviceToken) and retry
 * transient failures (5xx).
 */
@Component
@ConditionalOnProperty("app.push.native.apns.enabled", havingValue = "true")
class ApnsPushTransport(
    properties: WebPushProperties,
    private val tokenProvider: ApnsTokenProvider,
    private val payloadMapper: ApnsPayloadMapper,
    private val httpClient: HttpClient,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) : PushTransport {
    private val log = LoggerFactory.getLogger(ApnsPushTransport::class.java)

    private val config = properties.native.apns
    private val host = if (config.useSandbox) "api.sandbox.push.apple.com" else "api.push.apple.com"

    override fun supports(platform: PushPlatform, provider: PushProvider): Boolean =
        platform == PushPlatform.IOS && provider == PushProvider.APNS

    override fun send(endpoint: PushEndpoint, payload: PushPayload, ttlSeconds: Int): PushTransportResult {
        // Payload build (malformed / oversized) and token generation (bad .p8 key) are permanent
        // config errors — classify them as such and never retry. Only the network call is transient.
        val body = try {
            payloadMapper.toJson(payload)
        } catch (e: Exception) {
            return PushTransportResult.Failed(0, FailureClass.PERMANENT, e.message ?: "payload build failed")
        }
        val token = try {
            tokenProvider.token()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            log.error("apns.token.failed: endpoint={}, error={}", endpoint.id, e.message)
            return PushTransportResult.Failed(0, FailureClass.PERMANENT, "APNs auth token unavailable")
        }

        val builder = HttpRequest.newBuilder()
            .uri(URI.create("https://$host/3/device/${endpoint.endpoint}"))
            .version(HttpClient.Version.HTTP_2)
            .timeout(Duration.ofSeconds(10))
            .header("authorization", "bearer $token")
            .header("apns-topic", config.bundleId)
            .header("apns-push-type", "alert")
            .header("apns-priority", if (payload.priority == PushPriority.HIGH) "10" else "5")
            .header("apns-expiration", (clock.instant().epochSecond + ttlSeconds).toString())
        // apns-collapse-id has a 64-BYTE limit; only send it when it fits (the header is optional).
        if (payload.collapseKey.isNotBlank() && payload.collapseKey.encodeToByteArray().size <= APNS_COLLAPSE_ID_MAX) {
            builder.header("apns-collapse-id", payload.collapseKey)
        }
        val request = builder.POST(HttpRequest.BodyPublishers.ofString(body)).build()

        return try {
            val response: HttpResponse<String> = httpClient.send(request, BoundedBody.ofString())
            classify(response.statusCode(), response.body(), endpoint)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            log.warn("apns.send.failed: endpoint={}, error={}", endpoint.id, e.message)
            PushTransportResult.Failed(0, FailureClass.TRANSIENT, e.message ?: "transport error")
        }
    }

    private fun classify(status: Int, body: String, endpoint: PushEndpoint): PushTransportResult {
        if (status == 200) return PushTransportResult.Success()
        val reason = parseReason(body)
        val failureClass = when {
            status == 410 -> FailureClass.INVALID_RECIPIENT
            status == 400 && reason == "BadDeviceToken" -> FailureClass.INVALID_RECIPIENT
            // 403 ExpiredProviderToken is a stale JWT, not a device problem. Drop the cached token so
            // the next push signs a fresh one, and classify transient (do not prune the device).
            // (InvalidProviderToken falls through to PERMANENT — that's a wrong key/team, a config
            // error a fresh signature can't fix.)
            status == 403 && reason == "ExpiredProviderToken" -> {
                tokenProvider.invalidate()
                FailureClass.TRANSIENT
            }
            status == 429 -> FailureClass.RATE_LIMITED
            status in 500..599 -> FailureClass.TRANSIENT
            else -> FailureClass.PERMANENT
        }
        log.warn("apns.send.rejected: endpoint={}, status={}, reason={}", endpoint.id, status, reason)
        return PushTransportResult.Failed(status, failureClass, reason ?: "HTTP $status")
    }

    private fun parseReason(body: String): String? =
        try {
            objectMapper.readValue(body, Map::class.java)["reason"] as? String
        } catch (e: Exception) {
            null
        }

    companion object {
        private const val APNS_COLLAPSE_ID_MAX = 64
    }
}
