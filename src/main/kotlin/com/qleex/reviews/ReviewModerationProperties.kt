package com.qleex.reviews

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Kill-switch for PRE-publish review moderation. Default **false** = legacy auto-publish (new reviews
 * are created APPROVED and are public immediately). Flip ON (env `APP_REVIEW_MODERATION_ENABLED=true`)
 * to make new reviews start `PENDING_REVIEW` — hidden from every public read path and excluded from the
 * master's rating cache until an admin approves them via the existing moderation queue.
 *
 * Mirrors [com.qleex.masters.MasterModerationProperties]. The flag only governs the create-time stamp;
 * the public visibility + rating-cache predicates hard-require APPROVED regardless, so flipping OFF can
 * never un-hide an already-PENDING/REJECTED review. Auto-registered via `@ConfigurationPropertiesScan`.
 */
@ConfigurationProperties(prefix = "app.review.moderation")
data class ReviewModerationProperties(
    val enabled: Boolean = false,
)
