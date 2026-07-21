package com.qleex.common.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Gate for the prepositional-case (предложный падеж) overlay.
 *
 * The whole point of the overlay is that copy reading «Мастера красоты в
 * {город}» must be grammatical. If a new city lands in [CityRegistry.cities]
 * without a prepositional form, the copy silently regresses to the
 * nominative («в Москва») on that city's landing page — user- and
 * crawler-visible. The first test below is what makes that impossible.
 */
class CityPrepositionalNamesTest {

    /**
     * Cities whose name genuinely does not decline. Listed explicitly so the
     * "must differ from nominative" test below cannot be satisfied by lazily
     * copy-pasting the nominative into the overlay.
     */
    private val indeclinable = setOf("sochi", "tolyatti")

    @Test
    fun `every city in the registry has a prepositional form`() {
        val missing = CityRegistry.cities
            .filter { CityPrepositionalNames.forId(it.id) == null }
            .map { "${it.id} (${it.name})" }

        assertTrue(
            missing.isEmpty(),
            "Cities missing a prepositional form in CityPrepositionalNames: $missing. " +
                "Add them — otherwise their landing pages render «в ${'$'}{nominative}».",
        )
    }

    @Test
    fun `overlay has no entries for cities absent from the registry`() {
        val registryIds = CityRegistry.cities.map { it.id }.toSet()
        val orphans = CityPrepositionalNames.ids - registryIds

        assertTrue(orphans.isEmpty(), "Prepositional entries for unknown city ids: $orphans")
    }

    @Test
    fun `no prepositional form is blank`() {
        CityRegistry.cities.forEach { city ->
            assertTrue(
                city.namePrepositional.isNotBlank(),
                "Blank prepositional form for ${city.id}",
            )
        }
    }

    @Test
    fun `declinable cities actually decline`() {
        CityRegistry.cities
            .filterNot { it.id in indeclinable }
            .forEach { city ->
                assertFalse(
                    city.namePrepositional == city.name,
                    "${city.id}: prepositional form equals the nominative «${city.name}». " +
                        "Either decline it, or add the id to the indeclinable set with a reason.",
                )
            }
    }

    @Test
    fun `indeclinable cities keep the nominative form`() {
        indeclinable.forEach { id ->
            val city = CityRegistry.findById(id)
            assertTrue(city != null, "Indeclinable set references unknown city id: $id")
            assertEquals(city?.name, city?.namePrepositional, "$id must not decline")
        }
    }

    // ── Spot checks across every declension pattern ──────────────────────

    @Test
    fun `feminine a-ya stems decline to -e or -i`() {
        assertEquals("Москве", prepositionalOf("moscow"))
        assertEquals("Уфе", prepositionalOf("ufa"))
        assertEquals("Самаре", prepositionalOf("samara"))
        assertEquals("Казани", prepositionalOf("kazan"))
        assertEquals("Махачкале", prepositionalOf("makhachkala"))
    }

    @Test
    fun `masculine consonant-final stems take -e`() {
        assertEquals("Екатеринбурге", prepositionalOf("ekaterinburg"))
        assertEquals("Челябинске", prepositionalOf("chelyabinsk"))
        assertEquals("Новосибирске", prepositionalOf("novosibirsk"))
        assertEquals("Краснодаре", prepositionalOf("krasnodar"))
    }

    @Test
    fun `soft-sign feminine stems take -i`() {
        assertEquals("Перми", prepositionalOf("perm"))
        assertEquals("Твери", prepositionalOf("tver"))
        assertEquals("Тюмени", prepositionalOf("tyumen"))
        assertEquals("Астрахани", prepositionalOf("astrakhan"))
    }

    @Test
    fun `hyphenated adjective-plus-noun declines both elements`() {
        assertEquals("Санкт-Петербурге", prepositionalOf("spb"))
        assertEquals("Нижнем Новгороде", prepositionalOf("nizhny-novgorod"))
        assertEquals("Нижнем Тагиле", prepositionalOf("nizhny-tagil"))
        assertEquals("Великом Новгороде", prepositionalOf("veliky-novgorod"))
        assertEquals("Петропавловске-Камчатском", prepositionalOf("petropavlovsk"))
    }

    @Test
    fun `only the first element declines in prepositional-phrase names`() {
        assertEquals("Ростове-на-Дону", prepositionalOf("rostov"))
    }

    @Test
    fun `fluent-vowel and yo stems are handled`() {
        assertEquals("Орле", prepositionalOf("orel"))
        assertEquals("Йошкар-Оле", prepositionalOf("yoshkar-ola"))
    }

    @Test
    fun `neuter -ovo toponyms follow the literary declining norm`() {
        assertEquals("Иванове", prepositionalOf("ivanovo"))
        assertEquals("Кемерове", prepositionalOf("kemerovo"))
    }

    @Test
    fun `plural-form toponyms take -ah`() {
        assertEquals("Чебоксарах", prepositionalOf("cheboksary"))
    }

    // ── Fallback ─────────────────────────────────────────────────────────

    @Test
    fun `unknown city id falls back to the nominative it was given`() {
        assertEquals("Урюпинск", CityPrepositionalNames.of("uryupinsk", "Урюпинск"))
    }

    @Test
    fun `forId returns null for an unknown id`() {
        assertEquals(null, CityPrepositionalNames.forId("atlantis"))
    }

    private fun prepositionalOf(id: String): String? = CityRegistry.findById(id)?.namePrepositional
}
