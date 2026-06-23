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

enum class ContentPlatform { VK, TELEGRAM, AVITO }

enum class ContentTone { FRIENDLY, PROFESSIONAL, SALES }

data class ContentGenerationRequest(
    val platform: ContentPlatform,
    val tone: ContentTone,
    val masterName: String?,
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
