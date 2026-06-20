package com.qleex.chat.enums

/**
 * Inline-action discriminator for SYSTEM chat cards (C2). NULL on lifecycle cards
 * (request / confirmed / cancelled / completed / reminder — disambiguated by
 * [ChatMessageVisibility]); set on the client-facing auto-cards so the frontend can
 * render the matching inline action without parsing the freeform message text.
 */
enum class ChatSystemAction {
    /** Post-visit "leave a review" prompt — opens the review form. */
    REVIEW_REQUEST,

    /** Retention "time to rebook" nudge — deep-links back to the master. */
    REBOOK,
}
