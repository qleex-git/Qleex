package com.qleex.cities.dto

/**
 * Result of an IP→city lookup. Returned by `GET /api/v1/public/cities/detect`.
 *
 * The `source` and `confidence` fields are operational signals — they let the
 * frontend decide UX (a soft "Это ваш город?" banner only fires on
 * `source=GEOIP, confidence=HIGH`; on `FALLBACK` we don't bother the user
 * because the answer is definitionally a guess).
 *
 * @property cityId        canonical CityRegistry id (e.g. "moscow", "spb")
 * @property name          display name in Russian (e.g. "Москва")
 * @property slug          URL-safe slug (e.g. "moscow")
 * @property timezone      IANA timezone for the city (e.g. "Europe/Moscow")
 * @property source        where the answer came from
 * @property confidence    operational hint about reliability
 */
data class CityDetectionResultDto(
    val cityId: String,
    val name: String,
    val slug: String,
    val timezone: String,
    val source: Source,
    val confidence: Confidence,
) {
    enum class Source {
        /** Resolved from Nginx `X-Geo-City-GeonameId` header via MaxMind. */
        GEOIP,

        /** Cached lookup served from Redis (TTL 24h). */
        CACHE,

        /**
         * No GeoIP header (Nginx geoip2 module disabled / mmdb missing) or the
         * geoname id wasn't in [com.qleex.common.config.CityRegistry]. Caller
         * gets the default city — UX should not pretend we detected anything.
         */
        FALLBACK,
    }

    enum class Confidence {
        /** Public IP, MaxMind hit, mapped geoname id. */
        HIGH,

        /** Private IP, mobile carrier NAT (best-effort), or geoname-id maps to a parent region rather than the city itself. */
        LOW,
    }
}
