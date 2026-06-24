package com.qleex.content

import org.springframework.stereotype.Service

/**
 * Default [ContentGenerationPort]: deterministic RU caption templates, one polished variant per
 * [ContentStyle]. No LLM → RU-legal, no external dependency, useful immediately. Platform-agnostic —
 * the master picks a style (vibe), not a network, and the same text pastes into VK / Telegram / Avito /
 * Instagram alike. `{link}` is left as a token for the frontend to fill with the master's same-origin
 * booking URL. When a RU-legal LLM is wired this bean is replaced; the contract (a list of styled
 * variants, the `{link}` token, write-only) stays the same.
 *
 * Two template sets: service-specific (lead with the service + price) and generic (no service pinned).
 * The generic set is NOT "service templates with a 'Запись' fallback" on purpose — that produced
 * awkward "Запись … записывайтесь …" repetition; generic copy is written to read cleanly on its own.
 */
@Service
class TemplateContentProvider : ContentGenerationPort {

    override val providerName: String = "template"

    override fun generate(request: ContentGenerationRequest): List<ContentVariant> {
        val service = request.serviceTitle?.takeIf { it.isNotBlank() }
        val who = request.masterName?.takeIf { it.isNotBlank() }?.let { " у $it" } ?: ""
        val price = request.priceRubles?.takeIf { it > 0 }?.let { " — $it ₽" } ?: ""

        return ContentStyle.entries.map { style ->
            val text = if (service != null) serviceTemplate(style, service, who, price) else genericTemplate(style)
            ContentVariant(label = label(style), text = text)
        }
    }

    /** Service is pinned — lead with its name + price. */
    private fun serviceTemplate(style: ContentStyle, what: String, who: String, price: String): String = when (style) {
        ContentStyle.FRIENDLY ->
            "💅 $what$price$who\n\nЗаписывайтесь онлайн — выберите удобное время за пару кликов: {link}\nБуду рада видеть вас! ✨"
        ContentStyle.PROFESSIONAL ->
            "$what$price$who.\nОнлайн-запись доступна круглосуточно — выберите удобное время: {link}"
        // SALES is intentionally offer-first (no master name): the promo hook is the free slots, aimed at
        // new clients who don't yet know the master. The other four styles carry the name.
        ContentStyle.SALES ->
            "🔥 Есть свободные окна на этой неделе!\n$what$price — успейте записаться онлайн: {link}"
        ContentStyle.STORY ->
            "Каждая запись для меня — забота и внимание к деталям ✨\n$what$price$who — записывайтесь онлайн: {link}"
        ContentStyle.MINIMAL ->
            "$what$price. Запись онлайн: {link}"
    }

    /** No service pinned — clean generic copy (no "Запись"-as-subject fallback). */
    private fun genericTemplate(style: ContentStyle): String = when (style) {
        ContentStyle.FRIENDLY ->
            "💅 Записывайтесь онлайн — выберите удобное время за пару кликов: {link}\nБуду рада видеть вас! ✨"
        ContentStyle.PROFESSIONAL ->
            "Онлайн-запись доступна круглосуточно — выберите удобное время: {link}"
        ContentStyle.SALES ->
            "🔥 Есть свободные окна на этой неделе — успейте записаться онлайн: {link}"
        ContentStyle.STORY ->
            "Каждая запись для меня — забота и внимание к деталям ✨\nБуду рада видеть вас — записывайтесь онлайн: {link}"
        ContentStyle.MINIMAL ->
            "Онлайн-запись: {link}"
    }

    private fun label(style: ContentStyle): String = when (style) {
        ContentStyle.FRIENDLY -> "Дружелюбный"
        ContentStyle.PROFESSIONAL -> "Деловой"
        ContentStyle.SALES -> "Акция"
        ContentStyle.STORY -> "Личный"
        ContentStyle.MINIMAL -> "Лаконичный"
    }
}
