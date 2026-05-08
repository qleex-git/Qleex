package com.qleex.cities.sypexgeo

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * HMAC-SHA-256 IP cache-key generator with database versioning.
 *
 * Replaces the prior plain-SHA-256 hashIp — that was reversible by brute-force
 * over the 4-billion IPv4 space (no secret in the digest). HMAC keyed by
 * [GeoIpProperties.cachePepper] (or `app.auth.otp.pepper` when blank) makes
 * the cache key stable but unrecoverable without the secret.
 *
 * The key embeds the SypexGeo database build timestamp (`v<dbBuildEpoch>`) so
 * that a `.dat` refresh — which can shift a region's geoname mapping — is an
 * automatic cache invalidation. Until the new DB loads we fall back to `v0`
 * which is trivially distinct from any real timestamp.
 */
@Component
class HmacIpHasher(
    geoIpProps: GeoIpProperties,
    @Value("\${app.auth.otp.pepper:}") otpPepper: String,
    private val sypexGeo: ObjectProvider<SypexGeoDatabase>,
) {
    private val secret: ByteArray = run {
        val pepper = geoIpProps.cachePepper.takeIf { it.isNotBlank() } ?: otpPepper
        require(pepper.isNotBlank()) {
            "Geo cache pepper required: set app.geo.cache-pepper or app.auth.otp.pepper (OTP_PEPPER env)"
        }
        pepper.toByteArray(Charsets.UTF_8)
    }

    /** Returns versioned cache key: `geo:v<dbBuildEpoch>:<base64-hmac-32>`. */
    fun key(ip: String): String {
        val mac = Mac.getInstance(ALGO).apply { init(SecretKeySpec(secret, ALGO)) }
        val digest = mac.doFinal(ip.toByteArray(Charsets.UTF_8))
        val version = sypexGeo.ifAvailable?.status()?.builtAt?.epochSecond ?: 0L
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return "geo:v$version:${encoded.take(KEY_HMAC_LEN)}"
    }

    companion object {
        private const val ALGO = "HmacSHA256"
        // 32 base64 chars = 192 bits of HMAC output preserved — collision-safe.
        private const val KEY_HMAC_LEN = 32
    }
}
