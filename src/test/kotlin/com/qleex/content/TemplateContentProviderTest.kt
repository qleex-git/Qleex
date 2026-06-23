package com.qleex.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TemplateContentProviderTest {

    private val provider = TemplateContentProvider()

    private fun req(
        platform: ContentPlatform,
        tone: ContentTone = ContentTone.FRIENDLY,
        service: String? = "Маникюр",
        price: Long? = 1500L,
        name: String? = "Анна",
    ) = ContentGenerationRequest(platform, tone, name, "Москва", service, price)

    @Test
    fun `returns three variants with the requested tone first`() {
        val r = provider.generate(req(ContentPlatform.VK, tone = ContentTone.SALES))
        assertEquals(3, r.size)
        assertEquals("Акция", r.first().label) // SALES label, surfaced first
        assertEquals(setOf("Дружелюбный", "Деловой", "Акция"), r.map { it.label }.toSet())
    }

    @Test
    fun `every variant carries the link token for the frontend to fill`() {
        for (platform in ContentPlatform.entries) {
            provider.generate(req(platform)).forEach { assertTrue(it.text.contains("{link}"), "${platform} variant missing {link}") }
        }
    }

    @Test
    fun `embeds the service title and price`() {
        val r = provider.generate(req(ContentPlatform.VK, service = "Маникюр", price = 1500L))
        assertTrue(r.any { it.text.contains("Маникюр") && it.text.contains("1500") })
    }

    @Test
    fun `falls back to a generic caption with no price when there is no service`() {
        val r = provider.generate(req(ContentPlatform.AVITO, service = null, price = null))
        assertEquals(3, r.size)
        r.forEach { assertTrue(it.text.contains("{link}")) }
        assertFalse(r.any { it.text.contains("₽") }) // no price artifact when none supplied
    }

    @Test
    fun `provider name is template`() {
        assertEquals("template", provider.providerName)
    }
}
