package com.qleex.content

/**
 * Tier 2 #2 «AI-контент-студия» — the seam behind which the actual generator lives. Today the only
 * implementation is [TemplateContentProvider] (deterministic RU templates, no AI → RU-legal, no new
 * external dependency). When a RU-legal LLM (YandexGPT / GigaChat) is wired, a new implementation
 * replaces the bean (mirrors the built-but-dead payments provider port). WRITE-ONLY by design: this
 * produces post text only — it never touches the calendar, bookings, or money.
 */
interface ContentGenerationPort {
    fun generate(request: ContentGenerationRequest): List<ContentVariant>

    /** Surfaced to the master so they know whether copy is template- or AI-generated. */
    val providerName: String
}

/**
 * Caption styles the studio offers. Platform-agnostic by design: a master picks a vibe (warm, formal,
 * promo, personal, terse), not a social network — the same caption pastes anywhere. The generator
 * returns one ready-to-post variant per style as a gallery; there is no longer a platform axis.
 */
enum class ContentStyle { FRIENDLY, PROFESSIONAL, SALES, STORY, MINIMAL }

data class ContentGenerationRequest(
    val masterName: String?,
    /** Reserved for a future LLM provider (location-aware copy); [TemplateContentProvider] ignores it. */
    val city: String?,
    val serviceTitle: String?,
    val priceRubles: Long?,
)

/**
 * One generated caption. [text] may contain the literal token `{link}` where the master's booking
 * URL goes — the frontend substitutes its own same-origin URL (and renders the QR), so the backend
 * stays decoupled from the public base URL.
 */
data class ContentVariant(
    val label: String,
    val text: String,
)
