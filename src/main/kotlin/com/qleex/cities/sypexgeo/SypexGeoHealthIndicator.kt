package com.qleex.cities.sypexgeo

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.stereotype.Component

/**
 * Surfaces [SypexGeoDatabase] state on `actuator/health/sypexGeo` and via the
 * gauges [SypexGeoDatabase] registers (`sypexgeo_db_loaded`, `sypexgeo_db_age_seconds`,
 * `sypexgeo_db_records`). DOWN when the DB failed to load or its age exceeds
 * [SypexGeoProperties.maxAgeDays] — operators alert on `health: DOWN` to catch
 * silent cron failures.
 */
@Component("sypexGeo")
@ConditionalOnProperty(prefix = "app.geo.sypexgeo", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class SypexGeoHealthIndicator(
    private val database: SypexGeoDatabase,
    private val properties: SypexGeoProperties,
) : HealthIndicator {
    override fun health(): Health {
        val status = database.status()
        val maxAgeHours = properties.maxAgeDays * 24
        val ageOk = status.ageHours == null || status.ageHours <= maxAgeHours
        val builder = if (status.loaded && ageOk && status.lastError == null) Health.up() else Health.down()
        return builder
            .withDetail("loaded", status.loaded)
            .withDetail("dbPath", status.dbPath)
            .withDetail("builtAt", status.builtAt?.toString() ?: "unknown")
            .withDetail("ageHours", status.ageHours ?: -1)
            .withDetail("recordCount", status.recordCount)
            .withDetail("fileSize", status.fileSize)
            .withDetail("maxAgeHours", maxAgeHours)
            .withDetail("lastError", status.lastError ?: "")
            .build()
    }
}
