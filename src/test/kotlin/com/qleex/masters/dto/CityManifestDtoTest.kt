package com.qleex.masters.dto

import com.qleex.common.config.CityRecord
import com.qleex.common.config.CityRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CityManifestDtoTest {

    @Test
    fun `from maps every field and marks priority le 15 as popular`() {
        val popular = CityRecord(id = "msk", name = "Москва", slug = "moskva", timezone = "Europe/Moscow", region = "Москва", priority = 1, geonameId = 524901L)
        val niche = CityRecord(id = "x", name = "X", slug = "x", timezone = "Europe/Moscow", priority = 99)

        val p = CityManifestDto.from(popular)
        assertEquals("msk", p.id)
        assertEquals("Москва", p.name)
        assertEquals("moskva", p.slug)
        assertEquals("Europe/Moscow", p.timezone)
        assertEquals("Москва", p.region)
        assertEquals(524901L, p.geonameId)
        assertTrue(p.isPopular)

        assertFalse(CityManifestDto.from(niche).isPopular)
    }

    @Test
    fun `isPopular boundary is inclusive at the threshold`() {
        fun rec(priority: Int) = CityRecord(id = "c$priority", name = "C", slug = "c$priority", timezone = "Europe/Moscow", priority = priority)
        assertTrue(CityManifestDto.from(rec(CityRegistry.POPULAR_PRIORITY_THRESHOLD)).isPopular)
        assertFalse(CityManifestDto.from(rec(CityRegistry.POPULAR_PRIORITY_THRESHOLD + 1)).isPopular)
    }

    @Test
    fun `manifest covers the whole registry and preserves geonameIds`() {
        val manifest = CityRegistry.cities.map { CityManifestDto.from(it) }
        assertEquals(CityRegistry.cities.size, manifest.size)

        // Every registry city with a geonameId must carry it through unchanged —
        // this is exactly what the FE relies on to map a GeoIP geonameId → city.
        val byId = manifest.associateBy { it.id }
        CityRegistry.cities.filter { it.geonameId != null }.forEach { c ->
            assertEquals(c.geonameId, byId[c.id]?.geonameId, "geonameId drift for ${c.id}")
        }
    }
}
