package com.qleex.retention.enums

enum class SuppressionCategory {
    REBOOK_REMINDERS,
    DAILY_SUMMARY,
    BIRTHDAY_MESSAGES,
    AFTERCARE_TIPS,
    ABANDONED_BOOKING,

    // PR-§11.5 — admin marketing-stream campaigns. Single bucket: one
    // unsubscribe click opts the user out of ALL promo campaigns. Per-campaign
    // opt-out is a future extension (would need per-campaign SuppressionCategory
    // OR a separate `email_campaign_opt_outs(user_id, campaign_id)` table).
    PROMO_CAMPAIGNS,
}
