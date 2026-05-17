-- V56 — Two-operator-approval columns on `email_campaigns`.
--
-- PR-§11.5 hardening: converts the `docs/runbooks/email-campaigns-content-review.md`
-- two-operator rule from organisational policy to code-enforced gate.
-- Before this migration, any single admin could create a draft AND
-- click Schedule on it; the SQL audit query was the only after-the-fact
-- catch. Post-migration:
--
--  - `/schedule` rejects with 409 `EMAIL_CAMPAIGN_NOT_APPROVED` if
--    `approved_by_user_id IS NULL`.
--  - `/approve` rejects with 409 `EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN`
--    if the approver matches `created_by_user_id`.
--  - `/reject` clears the approval (returns the campaign to needs-review)
--    and records the rejection reason in `review_notes`.
--
-- Columns:
--   approved_by_user_id  — FK to users(id); ON DELETE SET NULL because
--     the audit-chain already records the approver via the
--     `EMAIL_CAMPAIGN_REVIEW_APPROVED` event metadata, so losing the
--     direct FK doesn't lose accountability.
--   approved_at          — timestamp of the most recent approval. NULL
--     means "needs review".
--   review_notes         — operator-supplied notes from `/approve` or
--     `/reject`. Held for the legal audit trail; not displayed to
--     campaign recipients.
--
-- Backfill posture: existing DRAFT rows stay NULL → must be approved
-- before /schedule. SCHEDULED/RUNNING/COMPLETED rows from before this
-- migration are grandfathered (the /schedule guard only fires on a NEW
-- schedule attempt, not on already-scheduled work).

ALTER TABLE email_campaigns
    ADD COLUMN approved_by_user_id UUID NULL REFERENCES users(id) ON DELETE SET NULL,
    ADD COLUMN approved_at         TIMESTAMPTZ NULL,
    ADD COLUMN review_notes        TEXT NULL;

-- Lookup partial index for the audit SQL in
-- `docs/runbooks/email-campaigns-content-review.md` — fast filter to
-- unapproved-but-scheduled (which would be an integrity break).
CREATE INDEX idx_email_campaigns_approved_by_user_id
    ON email_campaigns (approved_by_user_id)
    WHERE approved_by_user_id IS NOT NULL;
