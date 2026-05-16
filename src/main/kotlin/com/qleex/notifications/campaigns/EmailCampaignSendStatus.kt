package com.qleex.notifications.campaigns

/**
 * PR-§11.5 — per-recipient send-row lifecycle.
 *
 *   PENDING        → SENT            (provider returned 2xx)
 *   PENDING        → SUPPRESSED      (suppression-list hit at send time)
 *   PENDING        → CONSENT_DENIED  (marketing consent revoked between schedule and send)
 *   PENDING        → FAILED          (max attempts exhausted)
 *
 * No transitions out of any non-PENDING state. The status reaches a terminal
 * row at most once thanks to the worker's `FOR UPDATE SKIP LOCKED` pickup
 * plus the per-recipient `UNIQUE (campaign_id, user_id)` constraint.
 */
enum class EmailCampaignSendStatus {
    PENDING,
    SENT,
    SUPPRESSED,
    CONSENT_DENIED,
    FAILED,
}
