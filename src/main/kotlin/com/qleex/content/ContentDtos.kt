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
    /** Relative booking path; the frontend builds its same-origin URL + QR and substitutes `{link}`. */
    val bookingPath: String,
    /** "template" today; the real generator's name once a RU-legal LLM is wired. */
    val provider: String,
)
