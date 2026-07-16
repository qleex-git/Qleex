package com.qleex.notifications.push.transport.fcm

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
 * FCM (Firebase Cloud Messaging) HTTP v1 transport for Android — OAuth2 service-account auth.
 * Active only when app.push.native.fcm.enabled=true. Best-effort in RF (Firebase is
 * geo-unreliable there); RuStore is the primary Android transport.
 *
 * The device registration token is [PushEndpoint.endpoint]. A 404 means the token is
 * UNREGISTERED and is pruned; token-acquisition failures are transient (the token endpoint is the
 * dominant failure mode) so the push is retried rather than dropped.
 */
@Component
@ConditionalOnProperty("app.push.native.fcm.enabled", havingValue = "true")
class FcmPushTransport(
    properties: WebPushProperties,
    private val tokenProvider: FcmTokenProvider,
    private val payloadMapper: FcmPayloadMapper,
    private val httpClient: HttpClient,
) : PushTransport {
    private val log = LoggerFactory.getLogger(FcmPushTransport::class.java)

    private val sendUrl = "https://fcm.googleapis.com/v1/projects/${properties.native.fcm.projectId}/messages:send"

    override fun supports(platform: PushPlatform, provider: PushProvider): Boolean =
        platform == PushPlatform.ANDROID && provider == PushProvider.FCM

    override fun send(endpoint: PushEndpoint, payload: PushPayload, ttlSeconds: Int): PushTransportResult {
        val body = try {
            payloadMapper.toJson(payload, endpoint.endpoint, ttlSeconds)
        } catch (e: Exception) {
            return PushTransportResult.Failed(0, FailureClass.PERMANENT, e.message ?: "payload build failed")
        }
        val token = try {
            tokenProvider.accessToken()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            log.warn("fcm.token.failed: endpoint={}, error={}", endpoint.id, e.message)
            return PushTransportResult.Failed(0, FailureClass.TRANSIENT, "FCM access token unavailable")
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(sendUrl))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $token")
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
            log.warn("fcm.send.failed: endpoint={}, error={}", endpoint.id, e.message)
            PushTransportResult.Failed(0, FailureClass.TRANSIENT, e.message ?: "transport error")
        }
    }

    private fun classify(status: Int, endpoint: PushEndpoint): PushTransportResult {
        if (status == 200) return PushTransportResult.Success()
        val failureClass = when {
            status == 404 -> FailureClass.INVALID_RECIPIENT // UNREGISTERED — prune the token
            status == 401 -> {
                // OAuth token expired/invalid — drop the cache so the next push fetches a fresh one,
                // then classify transient (the device token is fine, don't prune it).
                tokenProvider.invalidate()
                FailureClass.TRANSIENT
            }
            status == 429 -> FailureClass.RATE_LIMITED
            status in 500..599 -> FailureClass.TRANSIENT
            else -> FailureClass.PERMANENT // 400 INVALID_ARGUMENT / 403 — config or payload
        }
        log.warn("fcm.send.rejected: endpoint={}, status={}", endpoint.id, status)
        return PushTransportResult.Failed(status, failureClass, "HTTP $status")
    }
}
