package com.qleex.cities.sypexgeo

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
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
 *
 * Pepper handling mirrors [com.qleex.auth.otp.OtpCodeService.init] —
 * required in prod/staging, optional in test/e2e/local where we fall back
 * to a fixed sentinel and log a warning. Cache values are non-PII city
 * IDs anyway; the pepper is defense-in-depth against IP-recovery via
 * brute-force.
 */
@Component
class HmacIpHasher(
    geoIpProps: GeoIpProperties,
    @Value("\${app.auth.otp.pepper:}") otpPepper: String,
    private val sypexGeo: ObjectProvider<SypexGeoDatabase>,
    environment: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private val secret: ByteArray = run {
        val configured = geoIpProps.cachePepper.takeIf { it.isNotBlank() } ?: otpPepper
        if (configured.isNotBlank()) {
            configured.toByteArray(Charsets.UTF_8)
        } else {
            val activeProfiles = environment.activeProfiles.toSet()
            val isInsecureProfile = activeProfiles.any { it in INSECURE_PROFILES }
            check(isInsecureProfile) {
                "Geo cache pepper required in profiles $activeProfiles. " +
                    "Set GEO_CACHE_PEPPER (or OTP_PEPPER as fallback) to a random secret (min 32 bytes base64)."
            }
            log.warn("[geo-cache] pepper is empty — using dev-only sentinel (profiles: {})", activeProfiles)
            DEV_FALLBACK_SENTINEL.toByteArray(Charsets.UTF_8)
        }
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
        private val INSECURE_PROFILES = setOf("local", "test", "e2e")
        private const val DEV_FALLBACK_SENTINEL = "qleex-dev-only-geo-cache-pepper-NEVER-USE-IN-PROD"
    }
}
