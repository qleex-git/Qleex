package com.qleex.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TemplateContentProviderTest {

    private val provider = TemplateContentProvider()

    private fun req(
        service: String? = "Маникюр",
        price: Long? = 1500L,
        name: String? = "Анна",
    ) = ContentGenerationRequest(name, "Москва", service, price)

    @Test
    fun `returns one variant per style with its RU label`() {
        val r = provider.generate(req())
        assertEquals(ContentStyle.entries.size, r.size)
        assertEquals(
            setOf("Дружелюбный", "Деловой", "Акция", "Личный", "Лаконичный"),
            r.map { it.label }.toSet(),
        )
    }

    @Test
    fun `every variant carries the link token - service and generic`() {
        provider.generate(req()).forEach { assertTrue(it.text.contains("{link}"), "${it.label} missing {link}") }
        provider.generate(req(service = null, price = null)).forEach { assertTrue(it.text.contains("{link}"), "${it.label} generic missing {link}") }
    }

    @Test
    fun `every service variant embeds the service title and price`() {
        provider.generate(req(service = "Маникюр", price = 1500L)).forEach {
            assertTrue(it.text.contains("Маникюр"), "${it.label} missing service title")
            assertTrue(it.text.contains("1500"), "${it.label} missing price")
        }
    }

    @Test
    fun `SALES is offer-first (no master name) while the others carry it`() {
        val r = provider.generate(req(name = "Анна"))
        assertFalse(r.first { it.label == "Акция" }.text.contains("Анна"), "SALES must not embed the master name")
        assertTrue(r.first { it.label == "Дружелюбный" }.text.contains("Анна"), "FRIENDLY must embed the master name")
    }

    @Test
    fun `falls back to clean generic copy when there is no service (no price, no doubled subject)`() {
        val r = provider.generate(req(service = null, price = null))
        assertEquals(ContentStyle.entries.size, r.size)
        r.forEach { assertTrue(it.text.contains("{link}")) }
        assertFalse(r.any { it.text.contains("₽") }) // no price artifact when none supplied
        // The old "Запись"-as-subject fallback produced awkward repetition — generic copy avoids it.
        assertFalse(r.any { it.text.contains("Запись. Запись") || it.text.startsWith("Запись —") })
    }

    @Test
    fun `provider name is template`() {
        assertEquals("template", provider.providerName)
    }
}
