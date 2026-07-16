package com.qleex.notifications.push.transport.apns

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.qleex.notifications.push.WebPushProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date

/**
 * Produces and caches the APNs provider authentication JWT (ES256, signed with the team's
 * .p8 key). Apple accepts a token for one hour and rejects refreshing it more often than
 * every 20 minutes, so we cache and rotate every ~50 minutes.
 *
 * The EC key is parsed lazily on first use (mirroring WebPushTransport's VAPID handling), so a
 * malformed key fails the individual push — not application startup.
 */
@Component
@ConditionalOnProperty("app.push.native.apns.enabled", havingValue = "true")
class ApnsTokenProvider(
    properties: WebPushProperties,
    private val clock: Clock,
) {
    companion object {
        private val REFRESH_INTERVAL: Duration = Duration.ofMinutes(50)
    }

    private val config = properties.native.apns
    private val signer: ECDSASigner by lazy { ECDSASigner(loadPrivateKey(config.privateKey)) }

    private data class Cached(val jwt: String, val issuedAt: Instant)

    @Volatile
    private var cached: Cached? = null

    fun token(): String {
        readCachedToken()?.let { return it }
        return synchronized(this) {
            readCachedToken() ?: run {
                val now = clock.instant()
                generate(now).also { cached = Cached(it, now) }
            }
        }
    }

    private fun readCachedToken(): String? =
        cached?.takeIf { Duration.between(it.issuedAt, clock.instant()) < REFRESH_INTERVAL }?.jwt

    /**
     * Drop the cached JWT so the next [token] call signs a fresh one. Called by the transport when
     * APNs itself rejects the token (403 ExpiredProviderToken / InvalidProviderToken) — our local
     * 50-min TTL can still consider a token valid after Apple has rejected it (clock skew, key
     * rotation), so without this the same rejected JWT would be reused until the TTL naturally lapses.
     */
    fun invalidate() {
        synchronized(this) { cached = null }
    }

    /** Eagerly parse the .p8 key and sign a throwaway token — used by the health check. Throws on a bad key. */
    fun validate() {
        generate(clock.instant())
    }

    private fun generate(now: Instant): String {
        val claims = JWTClaimsSet.Builder()
            .issuer(config.teamId)
            .issueTime(Date.from(now))
            .build()
        val header = JWSHeader.Builder(JWSAlgorithm.ES256).keyID(config.keyId).build()
        val signed = SignedJWT(header, claims)
        signed.sign(signer)
        return signed.serialize()
    }

    private fun loadPrivateKey(pem: String): ECPrivateKey {
        val body = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\\s".toRegex(), "")
        val der = Base64.getDecoder().decode(body)
        return KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der)) as ECPrivateKey
    }
}
