package com.qleex.notifications.push.transport.hms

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
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * HMS (Huawei Push Kit) transport for AppGallery / Huawei devices — OAuth2 client-credentials auth.
 * Active only when app.push.native.hms.enabled=true.
 *
 * HMS is unusual: a send returns HTTP 200 and signals the real outcome via a `code` string in the
 * body (80000000 = success). We classify on that code, falling back to HTTP status for non-200.
 */
@Component
@ConditionalOnProperty("app.push.native.hms.enabled", havingValue = "true")
class HmsPushTransport(
    properties: WebPushProperties,
    private val tokenProvider: HmsTokenProvider,
    private val payloadMapper: HmsPayloadMapper,
    private val httpClient: HttpClient,
    private val objectMapper: ObjectMapper,
) : PushTransport {
    private val log = LoggerFactory.getLogger(HmsPushTransport::class.java)

    private val sendUrl = "https://push-api.cloud.huawei.com/v2/${properties.native.hms.projectId}/messages:send"

    override fun supports(platform: PushPlatform, provider: PushProvider): Boolean =
        platform == PushPlatform.ANDROID && provider == PushProvider.HMS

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
            log.warn("hms.token.failed: endpoint={}, error={}", endpoint.id, e.message)
            return PushTransportResult.Failed(0, FailureClass.TRANSIENT, "HMS access token unavailable")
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
            classify(response.statusCode(), response.body(), endpoint)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            log.warn("hms.send.failed: endpoint={}, error={}", endpoint.id, e.message)
            PushTransportResult.Failed(0, FailureClass.TRANSIENT, e.message ?: "transport error")
        }
    }

    private fun classify(status: Int, body: String, endpoint: PushEndpoint): PushTransportResult {
        if (status != 200) {
            val failureClass = when {
                status == 401 -> {
                    // OAuth token expired/invalid — drop the cache so the next push re-exchanges.
                    tokenProvider.invalidate()
                    FailureClass.TRANSIENT
                }
                status == 429 -> FailureClass.RATE_LIMITED
                status in 500..599 -> FailureClass.TRANSIENT
                else -> FailureClass.PERMANENT
            }
            return PushTransportResult.Failed(status, failureClass, "HTTP $status")
        }

        val code = parseCode(body)
        if (code == "80000000") return PushTransportResult.Success()
        val failureClass = when (code) {
            // Invalid / stale registration token — prune it.
            "80300007", "80100000" -> FailureClass.INVALID_RECIPIENT
            // OAuth token expired/invalid — drop the cached token, then retry.
            "80200001", "80200003" -> {
                tokenProvider.invalidate()
                FailureClass.TRANSIENT
            }
            // Huawei internal error — retry (not a token problem, don't drop the cache).
            "81000001" -> FailureClass.TRANSIENT
            // Unparseable 200 body (code == null) — a transient serialization hiccup on Huawei's
            // side, not a recognized permanent error; retry rather than prune the device.
            null -> FailureClass.TRANSIENT
            // Structure / quota / permission errors — a fix is required, don't retry.
            else -> FailureClass.PERMANENT
        }
        log.warn("hms.send.rejected: endpoint={}, code={}", endpoint.id, code)
        return PushTransportResult.Failed(0, failureClass, "HMS code $code")
    }

    private fun parseCode(body: String): String? =
        try {
            objectMapper.readValue(body, Map::class.java)["code"] as? String
        } catch (e: Exception) {
            null
        }
}
