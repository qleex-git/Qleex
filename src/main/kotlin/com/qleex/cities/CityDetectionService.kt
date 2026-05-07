package com.qleex.cities

import com.qleex.cities.dto.CityDetectionResultDto
import com.qleex.cities.dto.CityDetectionResultDto.Confidence
import com.qleex.cities.dto.CityDetectionResultDto.Source
import com.qleex.common.config.CityRecord
import com.qleex.common.config.CityRegistry
import com.qleex.security.ClientIpResolver
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.time.Duration

/**
 * IP → city resolution.
 *
 * Sourcing:
 * 1. **Nginx-edge GeoIP**: `ngx_http_geoip2_module` looks up the client's
 *    `$remote_addr` against MaxMind GeoLite2-City.mmdb and sets
 *    `X-Geo-City-GeonameId` on the upstream request before we ever see it.
 *    See `deploy/nginx/qleex.conf`.
 * 2. **Redis cache**: hashed-IP → city.id, TTL 24h. Mobile-NAT and corporate
 *    egress IPs change hourly at most; a 24h cache hides the GeoIP work
 *    from 99%+ of repeat requests at near-zero cost.
 * 3. **Fallback**: Moscow. Highest-traffic city, lowest UX cost when wrong
 *    (user re-picks via the city sheet that's already on the page).
 *
 * Trust boundary (Wildberries pattern):
 *   We deliberately ignore `X-Forwarded-For` from clients. Nginx writes
 *   `X-Real-IP` from `$remote_addr` (the TCP-level peer) and that's the
 *   only IP we trust. [ClientIpResolver] enforces this — XFF entries from
 *   non-trusted proxies are skipped.
 *
 * Privacy:
 *   The IP is hashed (SHA-256) before becoming a Redis cache key. Plain IP
 *   is never persisted. TTL=24h auto-expires. See
 *   `docs/legal/geo-data-handling.md` for the 152-ФЗ posture.
 */
@Service
class CityDetectionService(
    private val ipResolver: ClientIpResolver,
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun detect(request: HttpServletRequest): CityDetectionResultDto {
        val ip = runCatching { resolveClientIp(request) }.getOrNull()
        val cacheKey = ip?.let { "geo:${hashIp(it)}" }

        // 1. Cache lookup.
        if (cacheKey != null) {
            try {
                redisTemplate.opsForValue().get(cacheKey)?.let { cachedId ->
                    CityRegistry.findById(cachedId)?.let { city ->
                        meterRegistry.counter("geo_detection_total", "outcome", "cache_hit").increment()
                        return city.asResult(Source.CACHE, Confidence.HIGH)
                    }
                }
            } catch (e: Exception) {
                // Redis down — log and proceed to GeoIP. Detection is non-critical;
                // never fail the request just because the cache is unavailable.
                log.debug("geo_cache_read_failed: {}", e.message)
            }
        }

        // 2. Nginx GeoIP header.
        val geonameId = request.getHeader(GEONAME_HEADER)
            ?.toLongOrNull()
            ?.takeIf { it > 0 } // nginx sets `0` when lookup misses
        val resolved = geonameId?.let(CityRegistry::findByGeonameId)
        if (resolved != null) {
            meterRegistry.counter("geo_detection_total", "outcome", "geoip_hit").increment()
            // Best-effort cache write. Failure is fine — next request rerolls.
            cacheKey?.let { runCatching { redisTemplate.opsForValue().set(it, resolved.id, CACHE_TTL) } }
            return resolved.asResult(Source.GEOIP, Confidence.HIGH)
        }

        // 3. Fallback.
        val reason = when {
            geonameId == null -> "no_geoip_header"
            else -> "unknown_geoname_$geonameId"
        }
        meterRegistry.counter("geo_detection_total", "outcome", "fallback", "reason", reason).increment()
        log.debug("geo_detection_fallback: ip={}, reason={}", ip?.let { hashIp(it).take(8) } ?: "unknown", reason)
        return FALLBACK_CITY.asResult(Source.FALLBACK, Confidence.LOW)
    }

    private fun CityRecord.asResult(source: Source, confidence: Confidence): CityDetectionResultDto =
        CityDetectionResultDto(
            cityId = id,
            name = name,
            slug = slug,
            timezone = timezone,
            source = source,
            confidence = confidence,
        )

    /**
     * Client IP for geo-detection. Two-tier resolution:
     *
     * 1. **Internal trusted callers** (Next.js middleware on loopback / docker
     *    network) forward the real client IP via `X-Qleex-Geo-IP`. We trust
     *    that header ONLY when the connection's [HttpServletRequest.getRemoteAddr]
     *    is a trusted proxy CIDR. Direct external traffic with a forged
     *    `X-Qleex-Geo-IP` is ignored.
     * 2. **Direct (Nginx-routed) callers** fall through to the standard
     *    [ClientIpResolver.resolve] which honours X-Real-IP / XFF / Forwarded
     *    with the same trusted-proxy guard.
     *
     * Defense-in-depth: Nginx is configured to strip `X-Qleex-*` from
     * client-incoming requests so the only path for this header to reach the
     * backend is through the Next.js middleware on loopback.
     */
    private fun resolveClientIp(request: HttpServletRequest): String? {
        val remoteAddr = request.remoteAddr
        if (remoteAddr != null && ipResolver.isTrustedProxy(remoteAddr)) {
            request.getHeader(QLEEX_GEO_IP_HEADER)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return ipResolver.resolve(request)
    }

    /** SHA-256 of the IP — short, stable, non-reversible cache key. */
    private fun hashIp(ip: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(ip.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Header set by Nginx ngx_http_geoip2_module via $geoip2_city_geoname_id. */
        const val GEONAME_HEADER = "X-Geo-City-GeonameId"

        /**
         * Internal-only header used by Next.js middleware to forward the real
         * client IP to the backend for IP→city lookup. Nginx strips this
         * header from incoming public traffic — see deploy/nginx/qleex.conf
         * `proxy_set_header X-Qleex-Geo-IP "";`.
         */
        const val QLEEX_GEO_IP_HEADER = "X-Qleex-Geo-IP"

        private val CACHE_TTL: Duration = Duration.ofHours(24)
        private val FALLBACK_CITY: CityRecord =
            CityRegistry.findById("moscow")
                ?: error("Moscow must exist in CityRegistry as the fallback city")
    }
}
