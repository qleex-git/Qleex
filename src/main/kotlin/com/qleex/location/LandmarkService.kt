package com.qleex.location

import org.springframework.cache.annotation.Cacheable
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import kotlin.math.roundToInt

/**
 * Reverse-landmark helper: given a (lat, lng), return a human-readable
 * Russian-market description like "Рядом с м. Тверская, Пресненский район"
 * or "Москва" as a fallback.
 *
 * Lookup order:
 *   1. nearest METRO within its own `radius_meters` → "Рядом с м. {name}"
 *   2. containing DISTRICT → ", {district}" (appended to metro line if any)
 *   3. containing CITY → ", {city}" (or standalone if no district)
 *   4. if nothing matches anywhere → null (caller shows coords/empty state)
 *
 * Used by:
 *   * MasterProfileService public projection (Phase 5 privacy) when the
 *     anonymous viewer only gets a grid-snapped pin and needs a textual
 *     label for the LocationCard.
 *   * LocationPicker Step 3 preview as a low-confidence fallback.
 *
 * Cached in Redis (TTL 24h) — the seed table is effectively immutable;
 * keys are rounded to 3 decimal places so cache fragmentation stays
 * bounded (roughly one entry per 100m × 100m bucket).
 */
@Service
class LandmarkService(
    private val jdbcTemplate: JdbcTemplate,
) {
    /**
     * @return formatted landmark phrase or `null` when no seed matches.
     */
    @Cacheable(
        value = ["landmark-lookup"],
        key = "T(java.lang.Math).round(#lat * 1000) + ':' + T(java.lang.Math).round(#lng * 1000)",
        unless = "#result == null",
    )
    fun describeByLandmark(lat: Double, lng: Double): String? {
        val metro = nearestMetroWithinRadius(lat, lng)
        val districtOrCity = containingDistrictOrCity(lat, lng)

        return when {
            metro != null && districtOrCity != null -> "Рядом с м. $metro, $districtOrCity"
            metro != null -> "Рядом с м. $metro"
            districtOrCity != null -> districtOrCity
            else -> null
        }
    }

    private fun nearestMetroWithinRadius(lat: Double, lng: Double): String? {
        val sql = """
            SELECT name
            FROM public.landmarks
            WHERE type = 'METRO'
              AND ST_DWithin(location, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, radius_meters)
            ORDER BY ST_Distance(location, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) ASC
            LIMIT 1
        """.trimIndent()
        return jdbcTemplate.query(sql, { rs, _ -> rs.getString(1) }, lng, lat, lng, lat)
            .firstOrNull()
    }

    private fun containingDistrictOrCity(lat: Double, lng: Double): String? {
        // Prefer DISTRICT (narrower radius, more specific); fall back to CITY.
        val sql = """
            SELECT name, type
            FROM public.landmarks
            WHERE type IN ('DISTRICT', 'CITY')
              AND ST_DWithin(location, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, radius_meters)
            ORDER BY
              CASE WHEN type = 'DISTRICT' THEN 0 ELSE 1 END,
              ST_Distance(location, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) ASC
            LIMIT 1
        """.trimIndent()
        return jdbcTemplate.query(sql, { rs, _ -> rs.getString("name") }, lng, lat, lng, lat)
            .firstOrNull()
    }

    /** For tests that want to bypass cache and hit the DB directly. */
    fun describeByLandmarkUncached(lat: Double, lng: Double): String? =
        describeByLandmark(roundCoord(lat), roundCoord(lng))

    private fun roundCoord(v: Double): Double = (v * 1000).roundToInt() / 1000.0

    /**
     * Distinct, name-ordered landmark options for the public catalog filter
     * chips. Only METRO / DISTRICT are selectable (CITY is not a filter). The
     * seed data is Moscow-only today, so this returns Moscow landmarks.
     *
     * Cached — the seed table is effectively immutable.
     */
    @Cacheable(value = ["landmark-options"], key = "#type")
    fun listLandmarkOptions(type: String): List<LandmarkOptionDto> {
        val normalized = type.trim().uppercase()
        require(normalized == "METRO" || normalized == "DISTRICT") {
            "type must be METRO or DISTRICT"
        }
        val sql = """
            SELECT DISTINCT name
            FROM public.landmarks
            WHERE type = CAST(? AS TEXT)
            ORDER BY name ASC
        """.trimIndent()
        return jdbcTemplate.query(sql, { rs, _ -> LandmarkOptionDto(rs.getString(1)) }, normalized)
    }
}

/** Selectable catalog-filter option for a metro station or district. */
data class LandmarkOptionDto(val name: String)
