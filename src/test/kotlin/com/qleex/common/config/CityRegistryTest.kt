package com.qleex.common.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class CityRegistryTest {

    @Test
    fun `no duplicate ids`() {
        val ids = CityRegistry.cities.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "Duplicate ids: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}")
    }

    @Test
    fun `no duplicate slugs`() {
        val slugs = CityRegistry.cities.map { it.slug }
        assertEquals(slugs.size, slugs.toSet().size, "Duplicate slugs: ${slugs.groupBy { it }.filter { it.value.size > 1 }.keys}")
    }

    @Test
    fun `no duplicate name-region pairs`() {
        val pairs = CityRegistry.cities.map { it.name to it.region }
        assertEquals(pairs.size, pairs.toSet().size, "Duplicate (name, region) pairs")
    }

    @Test
    fun `all timezones are valid IANA zones`() {
        for (city in CityRegistry.cities) {
            assertNotNull(
                runCatching { java.time.ZoneId.of(city.timezone) }.getOrNull(),
                "Invalid timezone '${city.timezone}' for city '${city.name}'"
            )
        }
    }

    @Test
    fun `has at least 50 cities`() {
        assertTrue(CityRegistry.cities.size >= 50, "Expected at least 50 cities, got ${CityRegistry.cities.size}")
    }

    // ── findById ─────────────────────────────────────────────────────────────

    @Test
    fun `findById returns city for known id`() {
        val city = CityRegistry.findById("moscow")
        assertNotNull(city)
        assertEquals("Москва", city!!.name)
        assertEquals("Europe/Moscow", city.timezone)
    }

    @Test
    fun `findById returns null for unknown id`() {
        assertNull(CityRegistry.findById("nonexistent"))
    }

    // ── resolve ──────────────────────────────────────────────────────────────

    @Test
    fun `resolve exact name match`() {
        val result = CityRegistry.resolve("Екатеринбург")
        assertInstanceOf<CityResolution.Exact>(result)
        assertEquals("ekaterinburg", (result as CityResolution.Exact).city.id)
    }

    @Test
    fun `resolve case-insensitive`() {
        val result = CityRegistry.resolve("екатеринбург")
        assertInstanceOf<CityResolution.Exact>(result)
        assertEquals("ekaterinburg", (result as CityResolution.Exact).city.id)
    }

    @Test
    fun `resolve yo-ye normalization`() {
        val result = CityRegistry.resolve("Орел")
        assertInstanceOf<CityResolution.Exact>(result)
        assertEquals("orel", (result as CityResolution.Exact).city.id)
    }

    @Test
    fun `resolve alias match`() {
        val result = CityRegistry.resolve("Екб")
        assertInstanceOf<CityResolution.AliasMatch>(result)
        assertEquals("ekaterinburg", (result as CityResolution.AliasMatch).city.id)
    }

    @Test
    fun `resolve English alias`() {
        val result = CityRegistry.resolve("Moscow")
        assertInstanceOf<CityResolution.AliasMatch>(result)
        assertEquals("moscow", (result as CityResolution.AliasMatch).city.id)
    }

    @Test
    fun `resolve SPB alias`() {
        val result = CityRegistry.resolve("SPB")
        assertInstanceOf<CityResolution.AliasMatch>(result)
        assertEquals("spb", (result as CityResolution.AliasMatch).city.id)
    }

    @Test
    fun `resolve Piter alias`() {
        val result = CityRegistry.resolve("Питер")
        assertInstanceOf<CityResolution.AliasMatch>(result)
        assertEquals("spb", (result as CityResolution.AliasMatch).city.id)
    }

    @Test
    fun `resolve not found`() {
        val result = CityRegistry.resolve("Несуществующий")
        assertInstanceOf<CityResolution.NotFound>(result)
    }

    @Test
    fun `resolve trims whitespace`() {
        val result = CityRegistry.resolve("  Москва  ")
        assertInstanceOf<CityResolution.Exact>(result)
        assertEquals("moscow", (result as CityResolution.Exact).city.id)
    }

    // ── search ───────────────────────────────────────────────────────────────

    @Test
    fun `search by prefix returns sorted by priority`() {
        val results = CityRegistry.search("Ново")
        assertTrue(results.isNotEmpty())
        assertTrue(results.any { it.id == "novosibirsk" })
        val priorities = results.map { it.priority }
        assertEquals(priorities, priorities.sorted())
    }

    @Test
    fun `search empty returns all sorted`() {
        val results = CityRegistry.search("")
        assertEquals(CityRegistry.cities.size, results.size)
        assertEquals("moscow", results.first().id)
    }

    @Test
    fun `search by alias prefix`() {
        val results = CityRegistry.search("Пит")
        assertTrue(results.any { it.id == "spb" })
    }

    // ── timezoneForCityId ────────────────────────────────────────────────────

    @Test
    fun `timezoneForCityId returns correct timezone`() {
        assertEquals("Asia/Yekaterinburg", CityRegistry.timezoneForCityId("ekaterinburg"))
        assertEquals("Europe/Moscow", CityRegistry.timezoneForCityId("moscow"))
    }

    @Test
    fun `timezoneForCityId returns default for unknown id`() {
        assertEquals("Europe/Moscow", CityRegistry.timezoneForCityId("nonexistent"))
    }

    // ── label ────────────────────────────────────────────────────────────────

    @Test
    fun `label without region shows only name`() {
        val city = CityRegistry.findById("moscow")!!
        assertEquals("Москва", CityRegistry.label(city))
    }

    @Test
    fun `label with region shows name and region`() {
        val city = CityRecord("test", "Кировск", "kirovsk", "Europe/Moscow", region = "Мурманская обл.")
        assertEquals("Кировск, Мурманская обл.", CityRegistry.label(city))
    }

    // ── normalizer ───────────────────────────────────────────────────────────

    @Test
    fun `normalizer handles yo`() {
        assertEquals("орел", CityNormalizer.normalize("Орёл"))
    }

    @Test
    fun `normalizer collapses spaces`() {
        assertEquals("нижний новгород", CityNormalizer.normalize("Нижний   Новгород"))
    }
}
