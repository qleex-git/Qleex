package com.qleex.cities

import com.qleex.cities.dto.CityDetectionResultDto
import com.qleex.cities.dto.CityDetectionResultDto.Confidence
import com.qleex.cities.dto.CityDetectionResultDto.Source
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.cities.sypexgeo.HmacIpHasher
import com.qleex.common.config.CityRecord
import com.qleex.common.config.CityRegistry
import com.qleex.security.ClientIpResolver
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration

/**
 * IP → city resolution.
 *
 * Pipeline (in order):
 * 1. **Redis cache** keyed on `geo:v<dbBuildEpoch>:<HMAC-SHA-256(ip)>`
 *    (see [HmacIpHasher]). The DB-build epoch in the key auto-invalidates
 *    the cache when the SypexGeo `.dat` is refreshed.
 * 2. **GeoIP source** via [GeoIpResolver]: chooses between the legacy
 *    nginx `X-Geo-City-GeonameId` header and the new SypexGeo backend
 *    lookup based on `app.geo.provider`. See `wise-yawning-sundae.md` plan
 *    for the 3-phase rollout.
 * 3. **Fallback Moscow** when no source produces a hit.
 *
 * Trust boundary (Wildberries pattern):
 *   We trust nginx's `X-Real-IP` (`$remote_addr`) only. [ClientIpResolver]
 *   accepts `X-Qleex-Geo-IP` solely from a trusted-proxy connection; nginx
 *   strips that header from public traffic so the only path it reaches the
 *   backend is via internal Next.js middleware.
 *
 * Privacy:
 *   IP is HMAC-SHA-256-keyed (not plain SHA-256 — that was reversible) before
 *   becoming a Redis cache key. Plain IP never persisted. TTL=24h.
 */
@Service
class CityDetectionService(
    private val ipResolver: ClientIpResolver,
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val geoIpResolver: GeoIpResolver,
    private val hmacIpHasher: HmacIpHasher,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun detect(request: HttpServletRequest): CityDetectionResultDto {
        val ip = runCatching { resolveClientIp(request) }.getOrNull()
        val cacheKey = ip?.takeIf { it != "unknown" }?.let { runCatching { hmacIpHasher.key(it) }.getOrNull() }

        // 1. Cache lookup (best-effort)
        if (cacheKey != null) {
            try {
                redisTemplate.opsForValue().get(cacheKey)?.let { cachedId ->
                    CityRegistry.findById(cachedId)?.let { city ->
                        meterRegistry.counter("geo_detection_total", "outcome", "cache_hit").increment()
                        return city.asResult(Source.CACHE, Confidence.HIGH)
                    }
                }
            } catch (e: Exception) {
                log.debug("geo_cache_read_failed: {}", e.message)
            }
        }

        // 2. GeoIP via provider dispatcher
        val resolution = if (ip != null && ip != "unknown") {
            geoIpResolver.resolve(ip, request)
        } else {
            GeoIpResolver.Resolution.Missed("ip_unresolvable")
        }
        val (resolvedCity, sourceLabel, fallbackReason) = unpackResolution(resolution)
        if (resolvedCity != null) {
            meterRegistry.counter(
                "geo_detection_total",
                "outcome", "geoip_hit",
                "source", sourceLabel,
            ).increment()
            cacheKey?.let { runCatching { redisTemplate.opsForValue().set(it, resolvedCity.id, CACHE_TTL) } }
            return resolvedCity.asResult(Source.GEOIP, Confidence.HIGH)
        }

        // 3. Fallback
        meterRegistry.counter(
            "geo_detection_total",
            "outcome", "fallback",
            "reason", fallbackReason,
        ).increment()
        log.debug("geo_detection_fallback: reason={}", fallbackReason)
        return FALLBACK_CITY.asResult(Source.FALLBACK, Confidence.LOW)
    }

    private data class Unpacked(val city: CityRecord?, val sourceLabel: String, val fallbackReason: String)

    private fun unpackResolution(resolution: GeoIpResolver.Resolution): Unpacked = when (resolution) {
        is GeoIpResolver.Resolution.FromHeader -> {
            val city = CityRegistry.findByGeonameId(resolution.geonameId)
            Unpacked(city, "header", if (city == null) "unknown_geoname_${resolution.geonameId}" else "")
        }
        is GeoIpResolver.Resolution.FromSypexGeo -> {
            // The free SxGeoCity edition's geoname ids are a different vintage than
            // our registry's GEONAME_ID_MAP, so resolve by NAME (SxGeo name_ru)
            // first; fall back to id for legacy/type-2 dbs that carry real geonames.
            val byName = resolution.nameRu?.takeIf { it.isNotBlank() }?.let { nm ->
                when (val res = CityRegistry.resolve(nm)) {
                    is com.qleex.common.config.CityResolution.Exact -> res.city
                    is com.qleex.common.config.CityResolution.AliasMatch -> res.city
                    else -> null
                }
            }
            val city = byName ?: CityRegistry.findByGeonameId(resolution.geonameId)
            Unpacked(city, "sypexgeo", if (city == null) "unknown_sypexgeo_${resolution.nameRu ?: resolution.geonameId}" else "")
        }
        is GeoIpResolver.Resolution.Missed -> Unpacked(null, "none", resolution.reason)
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
     * Client IP for geo-detection. Delegates to
     * [ClientIpResolver.resolveAllowingHeader] which trusts `X-Qleex-Geo-IP`
     * only from a trusted-proxy connection (Next.js middleware on loopback /
     * docker network). Defense-in-depth: nginx strips `X-Qleex-*` from
     * client-incoming requests so the only path for the header to reach the
     * backend is through internal-proxy traffic.
     */
    private fun resolveClientIp(request: HttpServletRequest): String =
        ipResolver.resolveAllowingHeader(request, QLEEX_GEO_IP_HEADER)

    companion object {
        /**
         * Internal-only header used by Next.js middleware to forward the real
         * client IP to the backend for IP→city lookup. Nginx strips this
         * header from incoming public traffic — see deploy/nginx/qleex.conf.
         */
        const val QLEEX_GEO_IP_HEADER = "X-Qleex-Geo-IP"

        private val CACHE_TTL: Duration = Duration.ofHours(24)
        private val FALLBACK_CITY: CityRecord =
            CityRegistry.findById("moscow")
                ?: error("Moscow must exist in CityRegistry as the fallback city")
    }
}
