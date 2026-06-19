package com.qleex.location

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Configuration for server-side address geocoding via DaData's free-tier
 * **suggest/address** API (returns `geo_lat`/`geo_lon`/`qc_geo`/`fias_id`/
 * `kladr_id` for a free-text query — Token-only, no `X-Secret`, unlike the paid
 * `clean/address` API).
 *
 * Backend uses its **own** `DADATA_TOKEN` and an independent daily budget so a
 * backfill can never starve the frontend's shared 10k/day suggest+geolocate pool
 * (see qleex-web `src/lib/server/dadata-quota.ts`). When [token] is blank the
 * service is a graceful no-op — saves proceed without coordinates.
 *
 * Auto-registered via `@ConfigurationPropertiesScan` on `Application.kt`.
 *
 * @property enabled            master switch; false → no HTTP, geocode returns null.
 * @property token              DaData API token (env `DADATA_TOKEN`).
 * @property suggestEndpoint    suggest/address URL.
 * @property timeoutMs          connect+read timeout per call.
 * @property dailyCap           hard ceiling of geocode calls per MSK day (Redis
 *                              counter); 0 = unlimited. Keeps backend spend off
 *                              the FE pool.
 * @property backfillEnabled    separate gate for the bulk backfill job.
 * @property backfillBatchSize  max rows processed per backfill invocation.
 * @property backfillRatePerSecond throttle between backfill calls (req/s).
 */
@ConfigurationProperties(prefix = "app.geo.dadata")
data class AddressGeocodingProperties(
    val enabled: Boolean = false,
    val token: String? = null,
    val suggestEndpoint: String = "https://suggestions.dadata.ru/suggestions/api/4_1/rs/suggest/address",
    val timeoutMs: Long = 5_000,
    val dailyCap: Int = 5_000,
    val backfillEnabled: Boolean = false,
    val backfillBatchSize: Int = 200,
    val backfillRatePerSecond: Double = 5.0,
) {
    /** True when live geocoding is switched on and a token is present. */
    fun isConfigured(): Boolean = enabled && !token.isNullOrBlank()
}
