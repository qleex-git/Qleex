package com.qleex.common.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CityRegistryGeonameTest {

    // ── Top-traffic cities must have geonameId mapped ────────────────────

    @Test
    fun `Moscow has geonameId 524901`() {
        val moscow = CityRegistry.findById("moscow")
        assertNotNull(moscow)
        assertEquals(524901L, moscow!!.geonameId)
    }

    @Test
    fun `findByGeonameId returns expected canonical cities`() {
        assertEquals("moscow", CityRegistry.findByGeonameId(524901L)?.id)
        assertEquals("spb", CityRegistry.findByGeonameId(498817L)?.id)
        assertEquals("novosibirsk", CityRegistry.findByGeonameId(1496747L)?.id)
        assertEquals("ekaterinburg", CityRegistry.findByGeonameId(1486209L)?.id)
        assertEquals("kazan", CityRegistry.findByGeonameId(551487L)?.id)
    }

    @Test
    fun `findByGeonameId returns null for unknown id`() {
        assertNull(CityRegistry.findByGeonameId(999_999_999L))
        assertNull(CityRegistry.findByGeonameId(0L))
        assertNull(CityRegistry.findByGeonameId(-1L))
    }

    @Test
    fun `top-25 cities by priority all have geonameId`() {
        // First-25 is roughly population-ranked. Without geonameId they fall
        // through to fallback Moscow on GeoIP lookup, which would mean ~85%
        // of RU users see "Москва" regardless of where they are.
        val top25 = CityRegistry.cities.sortedBy { it.priority }.take(25)
        val unmapped = top25.filter { it.geonameId == null }
        assertTrue(
            unmapped.isEmpty(),
            "Top-25 cities missing geonameId mapping: ${unmapped.map { it.id }}",
        )
    }

    @Test
    fun `geoname IDs are unique across the registry`() {
        // If two cities mapped to the same geoname id, findByGeonameId would
        // return whichever was indexed last and the "loser" would silently never
        // be GeoIP-detected.
        val mapped = CityRegistry.cities.mapNotNull { it.geonameId }
        assertEquals(mapped.size, mapped.toSet().size, "Duplicate geoname IDs across cities")
    }

    @Test
    fun `Makhachkala (geoname 569696) resolves to a real city — regression for HIGH-1`() {
        // Pre-fix: GEONAME_ID_MAP had key="makhachkala" but the actual city.id
        // was the bizarre "kurgan-msk" (copy-paste accident). The overlay
        // lookup by record.id always missed → Makhachkala visitors silently
        // fell through to fallback Moscow. This test pins the fix.
        val result = CityRegistry.findByGeonameId(569696L)
        assertNotNull(result, "geoname 569696 must resolve")
        assertEquals("Махачкала", result!!.name)
        assertEquals("makhachkala", result.id)
    }
}
