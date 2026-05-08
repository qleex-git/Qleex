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
        /**
         * Resolved from GeoIP — either the legacy nginx `X-Geo-City-GeonameId`
         * header (provider=header) or the SypexGeo backend lookup
         * (provider=sypexgeo|auto), per `app.geo.provider`. The exact source is
         * exposed in the metric `geo_detection_total{source="header|sypexgeo"}`;
         * the API DTO doesn't disclose it because clients shouldn't branch on
         * provider — that's an operational concern.
         */
        GEOIP,

        /** Cached lookup served from Redis (TTL 24h). */
        CACHE,

        /**
         * No GeoIP source produced a hit (header missing / nginx returned the
         * `0` sentinel / SypexGeo miss / unknown geoname id). Caller gets the
         * default city — UX should not pretend we detected anything.
         */
        FALLBACK,
    }

    enum class Confidence {
        /** Public IP, GeoIP hit, mapped geoname id. */
        HIGH,

        /** Private IP, mobile carrier NAT (best-effort), or geoname-id maps to a parent region rather than the city itself. */
        LOW,
    }
}
