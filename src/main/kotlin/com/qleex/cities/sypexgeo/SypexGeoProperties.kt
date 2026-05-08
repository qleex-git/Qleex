package com.qleex.cities.sypexgeo

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Configuration for the SypexGeo `.dat` reader.
 *
 * The database file ships from sypexgeo.net (anonymous CDN, BSD license) and
 * is installed via `deploy/scripts/install-sypexgeo.sh`. See
 * `docs/runbooks/sypexgeo-update.md` for the operator flow.
 */
@Validated
@ConfigurationProperties(prefix = "app.geo.sypexgeo")
data class SypexGeoProperties(
    /** Filesystem path to `SxGeoCity.dat`. Default matches the install script. */
    @field:NotBlank
    val dbPath: String = "/etc/sypexgeo/SxGeoCity.dat",
    /**
     * Master switch for loading the database at startup. When `false`, the
     * @Component is excluded entirely (see @ConditionalOnProperty), and
     * GeoIpResolver falls back to the legacy header path.
     */
    val enabled: Boolean = true,
    /**
     * Hard cap on database age before the health indicator reports DOWN.
     * Cron refreshes monthly; 90 days gives a 3-month grace window across
     * 2 missed cron cycles. Operators get an early warning via the gauge
     * `sypexgeo_db_age_seconds` long before this hard cap is hit.
     */
    @field:Min(7)
    val maxAgeDays: Long = 90,
)
