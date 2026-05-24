package com.qleex.masters.enums

/**
 * Moderation status for master-portfolio photos.
 *
 * `APPROVED` remains the default for new uploads (auto-publish UX preserved)
 * — a future product decision to switch to admin pre-approval would change
 * the entity default to `PENDING` and the upload-handler would withhold
 * publication until a moderator transitions the row.
 *
 * `PENDING` shipped 2026-05-24 so [com.qleex.admin.ModerationDigestScheduler]
 * can report real counts (until then the count query was a `0L` stub) and
 * so [com.qleex.masters.ImageProcessingHandler] can flip a flagged photo
 * into a re-review queue without forcing an immediate APPROVE/REJECT
 * binary. The V63 migration widens the `chk_portfolio_moderation_status`
 * CHECK constraint to include 'PENDING'.
 */
enum class ModerationStatus {
    PENDING,
    APPROVED,
    REJECTED,
}
