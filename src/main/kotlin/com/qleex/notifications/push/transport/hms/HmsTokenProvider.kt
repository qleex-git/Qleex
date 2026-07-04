package com.qleex.notifications.push.transport.hms

import com.qleex.notifications.push.WebPushProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Obtains and caches a Huawei OAuth 2.0 access token via the client-credentials flow (app ID +
 * secret — no JWT signing, unlike FCM), caching until shortly before expiry.
 */
@Component
@ConditionalOnProperty("app.push.native.hms.enabled", havingValue = "true")
class HmsTokenProvider(
    properties: WebPushProperties,
    private val httpClient: HttpClient,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    companion object {
        private const val TOKEN_ENDPOINT = "https://oauth-login.cloud.huawei.com/oauth2/v3/token"
        private const val DEFAULT_TTL_SECONDS = 3600L
        private const val EXPIRY_SKEW_SECONDS = 300L
    }

    private val config = properties.native.hms

    private data class Cached(val token: String, val expiresAt: Instant)

    private var cached: Cached? = null

    @Synchronized
    fun accessToken(): String {
        val now = clock.instant()
        val current = cached
        if (current != null && now.isBefore(current.expiresAt)) {
            return current.token
        }
        val (token, expiresInSeconds) = exchange()
        cached = Cached(token, now.plusSeconds(expiresInSeconds - EXPIRY_SKEW_SECONDS))
        return token
    }

    private fun exchange(): Pair<String, Long> {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(TOKEN_ENDPOINT))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(buildForm()))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "HMS token exchange failed: HTTP ${response.statusCode()}" }

        val parsed = objectMapper.readValue(response.body(), Map::class.java)
        val token = parsed["access_token"] as? String
            ?: error("HMS token exchange response missing access_token")
        val expiresIn = (parsed["expires_in"] as? Number)?.toLong() ?: DEFAULT_TTL_SECONDS
        return token to expiresIn
    }

    // internal so the form can be asserted in a unit test without draining the reactive body.
    internal fun buildForm(): String =
        "grant_type=client_credentials" +
            "&client_id=${enc(config.appId)}" +
            "&client_secret=${enc(config.appSecret)}"

    private fun enc(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
}
