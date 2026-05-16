package com.qleex.notifications.campaigns

/**
 * PR-§11.5 — email campaign lifecycle.
 *
 * Valid transitions:
 *   DRAFT       → SCHEDULED  (via POST /schedule, snapshots audience)
 *   DRAFT       → CANCELLED  (operator drops draft)
 *   SCHEDULED   → RUNNING    (scheduler picks up at scheduled_at)
 *   SCHEDULED   → CANCELLED  (operator cancels before run)
 *   RUNNING     → PAUSED     (manual /pause OR auto-PAUSE on bounce/complaint threshold)
 *   RUNNING     → COMPLETED  (worker drains PENDING to zero)
 *   RUNNING     → CANCELLED  (operator soft-cancels mid-flight)
 *   RUNNING     → FAILED     (unrecoverable error — rare)
 *   PAUSED      → RUNNING    (manual /resume)
 *   PAUSED      → CANCELLED  (operator gives up on a stuck campaign)
 *
 * Terminal states: COMPLETED, CANCELLED, FAILED. No transition out.
 */
enum class EmailCampaignStatus {
    DRAFT,
    SCHEDULED,
    RUNNING,
    PAUSED,
    COMPLETED,
    CANCELLED,
    FAILED,
    ;

    /** True if any further state change is forbidden. */
    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED || this == FAILED

    /** True if the draft is mutable (body / subject / audience filter can change). */
    val isMutableDraft: Boolean get() = this == DRAFT
}
