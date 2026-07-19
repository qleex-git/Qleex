package com.qleex.admin.audit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuditTitleRendererTest {

    @Test
    fun `resolves actor and reference names, localises time`() {
        val result = AuditTitleRenderer.render(
            template = "{actor} — живая запись: клиент {clientId}, услуга «{serviceId}», {startsAt}",
            actorName = "Валерия",
            metadata = mapOf(
                "clientId" to "9ec2c777-1c9e-4918-9e18-3170385028d2",
                "serviceId" to "016b9e4b-0f55-4505-9af3-674c3c50b2a7",
                "startsAt" to "2026-07-20T09:30:00Z",
                "source" to "WALK_IN",
            ),
            refNames = mapOf("clientId" to "Анна Петрова", "serviceId" to "Маникюр"),
        )
        assertTrue(result.startsWith("Валерия — живая запись: клиент Анна Петрова, услуга «Маникюр», "), result)
        // 09:30 UTC -> 12:30 Moscow (UTC+3), localised, raw ISO gone.
        assertTrue(result.contains("12:30 МСК"), result)
        assertTrue(result.contains("2026"), result)
        assertTrue(!result.contains("09:30") && !result.contains("2026-07-20T"), result)
    }

    @Test
    fun `missing actor falls back to Система`() {
        assertEquals("Система: клиент пришёл", AuditTitleRenderer.render("{actor}: клиент пришёл", null, emptyMap(), emptyMap()))
        assertEquals("Система: клиент пришёл", AuditTitleRenderer.render("{actor}: клиент пришёл", "  ", emptyMap(), emptyMap()))
    }

    @Test
    fun `unresolved reference keeps a short id so the operator can still search`() {
        val result = AuditTitleRenderer.render(
            template = "клиент {clientId}",
            actorName = null,
            metadata = mapOf("clientId" to "9ec2c777-1c9e-4918-9e18-3170385028d2"),
            refNames = mapOf("clientId" to null),
        )
        assertEquals("клиент #9ec2c777", result)
    }

    @Test
    fun `reference key with neither name nor id renders a dash`() {
        val result = AuditTitleRenderer.render("клиент {clientId}", null, emptyMap(), mapOf("clientId" to null))
        assertEquals("клиент —", result)
    }

    @Test
    fun `kopecks values render as rubles`() {
        assertEquals("Иван: чаевые 500₽", AuditTitleRenderer.render("{actor}: чаевые {amountKopecks}", "Иван", mapOf("amountKopecks" to 50000), emptyMap()))
        // Thousands separator is a non-breaking space.
        assertEquals(
            "скидка 3 000₽",
            AuditTitleRenderer.render("скидка {discountKopecks}", null, mapOf("discountKopecks" to 300000L), emptyMap()),
        )
    }

    @Test
    fun `plain values pass through and missing keys render a dash`() {
        assertEquals(
            "PENDING → —",
            AuditTitleRenderer.render("{oldStatus} → {newStatus}", null, mapOf("oldStatus" to "PENDING"), emptyMap()),
        )
    }

    @Test
    fun `a template with no placeholders is returned verbatim`() {
        assertEquals("Авто-завершение брони", AuditTitleRenderer.render("Авто-завершение брони", "Ignored", emptyMap(), emptyMap()))
    }
}
