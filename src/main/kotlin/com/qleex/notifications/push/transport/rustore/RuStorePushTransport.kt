package com.qleex.notifications.push.transport.rustore

import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.transport.BoundedBody
import com.qleex.notifications.push.transport.PushTransport
import com.qleex.notifications.push.transport.PushTransportResult
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * RuStore Push transport — the primary Android transport in RF (works on de-Googled devices, no
 * Google Play Services needed). Active only when app.push.native.rustore.enabled=true.
 *
 * Auth is a static service token from the RuStore Console (no OAuth exchange) presented as a Bearer
 * credential. The device push token is [PushEndpoint.endpoint].
 *
 * RuStore's send API is FCM-v1-modelled; its public docs don't fully enumerate error codes, so the
 * classification mirrors FCM: 404 -> prune, 429 -> rate-limit, 5xx -> transient, other 4xx -> permanent.
 */
@Component
@ConditionalOnProperty("app.push.native.rustore.enabled", havingValue = "true")
class RuStorePushTransport(
    properties: WebPushProperties,
    private val payloadMapper: RuStorePayloadMapper,
    private val httpClient: HttpClient,
) : PushTransport {
    private val log = LoggerFactory.getLogger(RuStorePushTransport::class.java)

    private val config = properties.native.rustore

    // Trim absorbs the Lockbox-paste-with-newline footgun (same hardening as Turnstile/SMSC secrets).
    private val serviceToken = config.serviceToken.trim()
    private val sendUrl = "https://vkpns.rustore.ru/v1/projects/${config.projectId}/messages:send"

    override fun supports(platform: PushPlatform, provider: PushProvider): Boolean =
        platform == PushPlatform.ANDROID && provider == PushProvider.RUSTORE

    override fun send(endpoint: PushEndpoint, payload: PushPayload, ttlSeconds: Int): PushTransportResult {
        val body = try {
            payloadMapper.toJson(payload, endpoint.endpoint, ttlSeconds)
        } catch (e: Exception) {
            return PushTransportResult.Failed(0, FailureClass.PERMANENT, e.message ?: "payload build failed")
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(sendUrl))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $serviceToken")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()

        return try {
            val response: HttpResponse<String> = httpClient.send(request, BoundedBody.ofString())
            classify(response.statusCode(), endpoint)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            log.warn("rustore.send.failed: endpoint={}, error={}", endpoint.id, e.message)
            PushTransportResult.Failed(0, FailureClass.TRANSIENT, e.message ?: "transport error")
        }
    }

    private fun classify(status: Int, endpoint: PushEndpoint): PushTransportResult {
        if (status == 200) return PushTransportResult.Success()
        val failureClass = when {
            status == 404 -> FailureClass.INVALID_RECIPIENT // stale token — prune
            status == 429 -> FailureClass.RATE_LIMITED
            status in 500..599 -> FailureClass.TRANSIENT
            else -> FailureClass.PERMANENT // 400 payload / 401 / 403 bad service token
        }
        log.warn("rustore.send.rejected: endpoint={}, status={}", endpoint.id, status)
        return PushTransportResult.Failed(status, failureClass, "HTTP $status")
    }
}
