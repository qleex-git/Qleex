package com.qleex.content

import org.springframework.stereotype.Service

/**
 * Default [ContentGenerationPort]: deterministic RU caption templates per platform/tone. No LLM →
 * RU-legal, no external dependency, useful immediately. `{link}` is left as a token for the frontend
 * to fill with the master's same-origin booking URL. When a RU-legal LLM is wired this bean is
 * replaced; the contract (3 variants, `{link}` token, write-only) stays the same.
 */
@Service
class TemplateContentProvider : ContentGenerationPort {

    override val providerName: String = "template"

    override fun generate(request: ContentGenerationRequest): List<ContentVariant> {
        val what = request.serviceTitle?.takeIf { it.isNotBlank() } ?: "Запись"
        val who = request.masterName?.takeIf { it.isNotBlank() }?.let { " у $it" } ?: ""
        val price = request.priceRubles?.takeIf { it > 0 }?.let { " — $it ₽" } ?: ""

        val byTone = buildForPlatform(request.platform, what, who, price)
        // Requested tone first; the master sees their pick on top and can scroll the alternatives.
        val ordered = listOf(request.tone) + ContentTone.entries.filter { it != request.tone }
        return ordered.map { tone -> ContentVariant(label = label(tone), text = byTone.getValue(tone)) }
    }

    private fun buildForPlatform(platform: ContentPlatform, what: String, who: String, price: String): Map<ContentTone, String> =
        when (platform) {
            ContentPlatform.VK -> mapOf(
                ContentTone.FRIENDLY to "💅 $what$price$who\n\nЗапишись онлайн за пару кликов — выбирай удобное время: {link}\nБуду рада видеть! ✨",
                ContentTone.PROFESSIONAL to "$what$price$who.\nОнлайн-запись доступна круглосуточно: {link}",
                ContentTone.SALES to "🔥 Есть свободные окна на этой неделе!\n$what$price — успей записаться: {link}",
            )
            ContentPlatform.TELEGRAM -> mapOf(
                ContentTone.FRIENDLY to "Привет! 👋 Записывайся на $what$who — онлайн и без звонков: {link}",
                ContentTone.PROFESSIONAL to "$what$price. Онлайн-запись: {link}",
                ContentTone.SALES to "⚡️ Свободные слоты на $what$price — бронируй сейчас: {link}",
            )
            ContentPlatform.AVITO -> mapOf(
                ContentTone.FRIENDLY to "$what$who. Записывайтесь онлайн в удобное время: {link}",
                ContentTone.PROFESSIONAL to "Услуга: $what$price. Онлайн-запись: {link}",
                ContentTone.SALES to "$what$price. Свободные окна — запишитесь онлайн: {link}",
            )
        }

    private fun label(tone: ContentTone): String = when (tone) {
        ContentTone.FRIENDLY -> "Дружелюбный"
        ContentTone.PROFESSIONAL -> "Деловой"
        ContentTone.SALES -> "Акция"
    }
}
