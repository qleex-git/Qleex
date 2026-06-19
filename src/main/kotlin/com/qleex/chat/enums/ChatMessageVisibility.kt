package com.qleex.chat.enums

/**
 * Audience of a chat message. Most messages are [ALL] (both participants see them).
 * System cards may be scoped: a "new booking request" card is [MASTER_ONLY] (the client
 * must never see it), a "leave a review" prompt is [CLIENT_ONLY]. The server filters every
 * read path by viewer role; the client also gates defensively.
 */
enum class ChatMessageVisibility {
    ALL,
    MASTER_ONLY,
    CLIENT_ONLY,
}
