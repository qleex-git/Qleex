-- Audit-2026-05-09 Phase 7 part 2: email suppression list.
--
-- Why we need it. Yandex Postbox does not provide an account-level suppression
-- API analogous to AWS SES `PutSuppressedDestination` (verified against
-- yandex.cloud/ru/docs/postbox/operations/ on 2026-05-09 — no `*-suppression`
-- pages exist). This means: after a hard bounce or spam complaint, Postbox
-- does NOT prevent us from re-sending to that address; if we keep sending,
-- our sender reputation degrades and Postbox eventually starts rejecting our
-- traffic outright. We therefore maintain the suppression list ourselves.
--
-- Population. PostboxWebhookEventDispatcher writes a row when:
--   * Bounce with bounceType=Permanent
--   * Complaint (any subtype)
-- Manual ops can also INSERT for compliance unsubscribes / abuse reports.
--
-- Consumption. EmailDeliveryService.send checks this table BEFORE the SES
-- SDK call and short-circuits to FailureClass.PERMANENT (bypassing retry
-- queue). This is the only barrier that protects sender reputation against
-- repeat-send to a known-bad recipient.
--
-- Schema notes:
--   * `email` is the canonical key (lowercased, trimmed at the writer; the
--     CHECK enforces lowercase to make accidental case-mismatch impossible).
--   * `reason` is a VARCHAR enum (HARD_BOUNCE / COMPLAINT / MANUAL) — JPA
--     side mirrors via @Enumerated(STRING).
--   * `source_message_id` correlates back to the NotificationDelivery row
--     that triggered the suppression — useful when an ops engineer needs
--     to investigate a specific bounce.
--   * `bounce_subtype` captures `bounceSubType` from Postbox (e.g.
--     "Undetermined", "MailboxFull"); nullable because Complaint events
--     don't carry it.
--   * No `removed_at` / soft-delete column: a suppressed address removal
--     is rare enough to be a manual DELETE with audit trail in app logs,
--     not a regular state transition.

CREATE TABLE email_suppression (
    email             VARCHAR(254) PRIMARY KEY,
    reason            VARCHAR(32)  NOT NULL,
    bounce_subtype    VARCHAR(64),
    source_message_id VARCHAR(128),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    notes             VARCHAR(512),
    CONSTRAINT email_suppression_reason_check
        CHECK (reason IN ('HARD_BOUNCE', 'COMPLAINT', 'MANUAL')),
    CONSTRAINT email_suppression_email_lowercase
        CHECK (email = lower(email))
);

-- Recent suppressions for ops audit / DataLens dashboards. Heaviest read
-- pattern is "show me last 7 days" — index on created_at desc covers it.
CREATE INDEX idx_email_suppression_created_at
    ON email_suppression (created_at DESC);

-- The PK on `email` already covers the hot read (pre-send check) — no
-- additional index needed for that path.
