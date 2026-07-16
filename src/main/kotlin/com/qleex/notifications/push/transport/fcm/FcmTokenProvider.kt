package com.qleex.notifications.push.transport.fcm

import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.transport.BoundedBody
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Date

/**
 * Obtains and caches a short-lived OAuth 2.0 access token for the FCM HTTP v1 API using the
 * service-account JWT-bearer flow: sign an RS256 assertion with the SA private key, exchange it at
 * Google's token endpoint, cache the returned `access_token` until shortly before it expires.
 *
 * The RSA key is parsed lazily so a malformed key fails a push, not application startup.
 */
@Component
@ConditionalOnProperty("app.push.native.fcm.enabled", havingValue = "true")
class FcmTokenProvider(
    properties: WebPushProperties,
    private val httpClient: HttpClient,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    companion object {
        private const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        private const val SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
        private const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:jwt-bearer"
        private const val ASSERTION_TTL_SECONDS = 3600L
        private const val EXPIRY_SKEW_SECONDS = 300L
    }

    private val config = properties.native.fcm
    private val signer: RSASSASigner by lazy { RSASSASigner(loadPrivateKey(config.privateKey)) }

    private data class Cached(val token: String, val expiresAt: Instant)

    @Volatile
    private var cached: Cached? = null

    fun accessToken(): String {
        // Fast path: a valid cached token needs no lock. Only the refresh is serialized, so the
        // blocking token exchange never runs while other threads hold-and-wait on a valid token.
        readCachedToken()?.let { return it }
        return synchronized(this) {
            readCachedToken() ?: run {
                val (token, expiresInSeconds) = exchange()
                cached = Cached(token, clock.instant().plusSeconds(expiresInSeconds - EXPIRY_SKEW_SECONDS))
                token
            }
        }
    }

    private fun readCachedToken(): String? = cached?.takeIf { clock.instant().isBefore(it.expiresAt) }?.token

    /**
     * Drop the cached access token so the next [accessToken] call re-exchanges. Called by the
     * transport when FCM rejects the token (HTTP 401) — the cached token's local `expiresAt` can
     * still be in the future when Google has already revoked/expired it, so without this the same
     * rejected token would be served until `expiresAt` naturally lapses (~55 min).
     */
    fun invalidate() {
        synchronized(this) { cached = null }
    }

    private fun exchange(): Pair<String, Long> {
        val assertion = buildAssertion()
        val form = "grant_type=${enc(GRANT_TYPE)}&assertion=${enc(assertion)}"
        val request = HttpRequest.newBuilder()
            .uri(URI.create(TOKEN_ENDPOINT))
            .timeout(java.time.Duration.ofSeconds(10))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build()

        val response: HttpResponse<String> = httpClient.send(request, BoundedBody.ofString())
        check(response.statusCode() == 200) { "FCM token exchange failed: HTTP ${response.statusCode()}" }

        val parsed = objectMapper.readValue(response.body(), Map::class.java)
        val token = parsed["access_token"] as? String
            ?: error("FCM token exchange response missing access_token")
        val expiresIn = (parsed["expires_in"] as? Number)?.toLong() ?: ASSERTION_TTL_SECONDS
        return token to expiresIn
    }

    /** Eagerly parse the service-account key and sign an assertion — used by the health check. Throws on a bad key. */
    fun validate() {
        buildAssertion()
    }

    // internal (not private) so the assertion's signature and claims can be verified in a unit test
    // without draining the reactive request body.
    internal fun buildAssertion(): String {
        val now = clock.instant()
        val claims = JWTClaimsSet.Builder()
            .issuer(config.clientEmail)
            .audience(TOKEN_ENDPOINT)
            .claim("scope", SCOPE)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(ASSERTION_TTL_SECONDS, ChronoUnit.SECONDS)))
            .build()
        val header = JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).build()
        val signed = SignedJWT(header, claims)
        signed.sign(signer)
        return signed.serialize()
    }

    private fun enc(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun loadPrivateKey(pem: String): RSAPrivateKey {
        val body = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\\s".toRegex(), "")
        val der = Base64.getDecoder().decode(body)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateKey
    }
}
