package com.qleex.content

import java.util.UUID

data class GenerateContentRequestDto(
    val platform: ContentPlatform,
    /** Optional — when set (and owned by this master) the caption mentions the service + price. */
    val serviceId: UUID? = null,
    val tone: ContentTone = ContentTone.FRIENDLY,
)

data class GeneratedContentDto(
    val variants: List<ContentVariant>,
    /**
     * Vanity booking path `/m/{slug}`; the frontend builds its client-origin URL + QR and substitutes
     * the `{link}` token. Null when the master has no slug — the UI then prompts them to set one.
     */
    val bookingPath: String?,
    /** "template" today; the real generator's name once a RU-legal LLM is wired. */
    val provider: String,
)
