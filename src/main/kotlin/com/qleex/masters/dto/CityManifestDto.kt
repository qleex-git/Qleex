package com.qleex.masters.dto

import com.qleex.common.config.CityRecord
import com.qleex.common.config.CityRegistry

/**
 * Lightweight, DB-free, cacheable projection of a [CityRecord] — the canonical
 * city list the frontend uses to seed/validate its `FALLBACK_CITIES` bootstrap
 * set so the two can't drift (unlike [CityDto], this carries `geonameId` and
 * omits the per-city supply count that requires a DB query).
 */
data class CityManifestDto(
    val id: String,
    val name: String,
    /** [name] in the Russian prepositional case — «в Москве», not «в Москва». */
    val namePrepositional: String,
    val slug: String,
    val timezone: String,
    val region: String?,
    val geonameId: Long?,
    val isPopular: Boolean,
) {
    companion object {
        fun from(c: CityRecord): CityManifestDto =
            CityManifestDto(
                c.id, c.name, c.namePrepositional, c.slug, c.timezone, c.region, c.geonameId,
                c.priority <= CityRegistry.POPULAR_PRIORITY_THRESHOLD,
            )
    }
}
