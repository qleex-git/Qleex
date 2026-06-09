package com.qleex.retention.enums

enum class SuppressionCategory {
    REBOOK_REMINDERS,
    DAILY_SUMMARY,
    BIRTHDAY_MESSAGES,
    AFTERCARE_TIPS,
    ABANDONED_BOOKING,

    // Post-visit "how was your visit?" review prompt (C1). Transactional
    // follow-up to the client's own completed booking; opt-out from row one.
    REVIEW_REQUESTS,

    // PR-§11.5 — admin marketing-stream campaigns. Single bucket: one
    // unsubscribe click opts the user out of ALL promo campaigns. Per-campaign
    // opt-out is a future extension (would need per-campaign SuppressionCategory
    // OR a separate `email_campaign_opt_outs(user_id, campaign_id)` table).
    PROMO_CAMPAIGNS,
}
