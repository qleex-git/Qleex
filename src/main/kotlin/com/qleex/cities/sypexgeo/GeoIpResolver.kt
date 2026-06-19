package com.qleex.cities.sypexgeo

import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/**
 * Single point of dispatch for IP→geoname resolution. Drives the 3-phase
 * SypexGeo rollout via [GeoIpProperties.provider]:
 *
 *  - **header** (default, Phase 1): read [GEONAME_HEADER] set by nginx
 *    `ngx_http_geoip2_module`. Existing production path. If [SypexGeoDatabase]
 *    is loaded, also runs a **shadow** lookup and emits a parity counter so
 *    operators can validate the SypexGeo path before flipping it primary.
 *
 *  - **auto** (Phase 2): try SypexGeo first, fall back to header on miss/error.
 *    Header path remains as safety net during the validation window.
 *
 *  - **sypexgeo** (Phase 3): SypexGeo only. Header ignored. To be enabled
 *    only after auto-mode parity metrics show <5% mismatch over ≥7 days.
 */
@Component
class GeoIpResolver(
    private val geoIpProperties: GeoIpProperties,
    private val sypexGeoProvider: ObjectProvider<SypexGeoDatabase>,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    sealed class Resolution {
        /** GeoIP succeeded via the nginx header path. */
        data class FromHeader(val geonameId: Long) : Resolution()

        /** GeoIP succeeded via the backend SypexGeo lookup. [nameRu] is the SxGeo
         *  Russian city name (preferred for resolution — the free SxGeoCity geoname
         *  ids are a different vintage than our registry map). */
        data class FromSypexGeo(val geonameId: Long, val nameRu: String? = null) : Resolution()

        /** No GeoIP source produced a hit. [reason] is a metric-safe label. */
        data class Missed(val reason: String) : Resolution()
    }

    fun resolve(ip: String, request: HttpServletRequest): Resolution {
        return when (geoIpProperties.provider) {
            "header" -> resolveHeaderWithShadow(ip, request)
            "sypexgeo" -> resolveSypexGeo(ip)
            "auto" -> {
                val sx = resolveSypexGeo(ip)
                if (sx is Resolution.FromSypexGeo) sx else resolveHeader(request)
            }
            else -> Resolution.Missed("provider_unknown")
        }
    }

    private fun resolveHeaderWithShadow(ip: String, request: HttpServletRequest): Resolution {
        val headerResolution = resolveHeader(request)
        // Shadow run for parity metric — only when SypexGeo is loaded
        val sxgeo = sypexGeoProvider.ifAvailable
        if (sxgeo != null) {
            val sxResult = sxgeo.lookup(ip)
            val parity = computeParity(headerResolution, sxResult)
            meterRegistry.counter("geo_detection_parity_total", "result", parity).increment()
        }
        return headerResolution
    }

    private fun resolveHeader(request: HttpServletRequest): Resolution {
        val raw = request.getHeader(GEONAME_HEADER)?.toLongOrNull()
        return when {
            raw == null -> Resolution.Missed("no_geoip_header")
            raw == 0L -> Resolution.Missed("geoip_miss")
            raw < 0L -> Resolution.Missed("invalid_geoip_header")
            else -> Resolution.FromHeader(raw)
        }
    }

    private fun resolveSypexGeo(ip: String): Resolution {
        val sxgeo = sypexGeoProvider.ifAvailable
            ?: return Resolution.Missed("sypexgeo_unavailable")
        return when (val r = sxgeo.lookup(ip)) {
            is SypexGeoDatabase.LookupResult.Hit -> Resolution.FromSypexGeo(r.geonameId, r.nameRu)
            SypexGeoDatabase.LookupResult.Miss -> Resolution.Missed("sypexgeo_miss")
            SypexGeoDatabase.LookupResult.InvalidIp -> Resolution.Missed("invalid_ip")
            SypexGeoDatabase.LookupResult.ReservedIp -> Resolution.Missed("reserved_ip")
            SypexGeoDatabase.LookupResult.UnsupportedIpv6 -> Resolution.Missed("unsupported_ipv6")
            is SypexGeoDatabase.LookupResult.Error -> {
                log.warn("[geo] sypexgeo lookup error: {}", r.reason)
                Resolution.Missed("sypexgeo_error")
            }
        }
    }

    private fun computeParity(headerResult: Resolution, sxResult: SypexGeoDatabase.LookupResult): String {
        val headerId = (headerResult as? Resolution.FromHeader)?.geonameId
        val sxId = (sxResult as? SypexGeoDatabase.LookupResult.Hit)?.geonameId
        return when {
            headerId != null && sxId != null && headerId == sxId -> "match"
            headerId != null && sxId != null -> "mismatch_geoname"
            headerId != null && sxId == null -> "header_only"
            headerId == null && sxId != null -> "sxgeo_only"
            else -> "both_missed"
        }
    }

    companion object {
        /** Header set by nginx ngx_http_geoip2_module via $geoip2_city_geoname_id. */
        const val GEONAME_HEADER = "X-Geo-City-GeonameId"
    }
}
