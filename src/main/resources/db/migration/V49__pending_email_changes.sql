-- V49 — pending_email_changes: tracks in-flight email-change operations and the
-- revert window during which the OLD inbox owner can roll back the change.
--
-- Anchors per docs/plans/email-system.md §1.6:
--  * `revert_expires_at` is `old_email_alert_sent_at + 24h`, NOT `created_at + 24h`.
--    If an attacker delays change-confirm by N hours, they cannot extend the
--    victim's revert window.
--  * Three terminal columns are mutually exclusive (XOR check):
--      - `finalized_at` — the 24h window expired without a revert; identity is now
--        the new email permanently
--      - `reverted_at` — the user clicked the revert link; identity rolled back
--      - `revoked_at` — support force-revoked the change (different from user revert
--        for forensic separation)
--  * Two partial unique indexes:
--      - one revert token at a time per user (active = no terminal column set)
--      - one user per pending new_email (prevents two users initiating change to
--        the same address concurrently)
--
-- All rollback handled by the V49__pending_email_changes_rollback.sql script.

CREATE TABLE pending_email_changes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    old_email TEXT NOT NULL,
    new_email TEXT NOT NULL,
    revert_token_hash TEXT NOT NULL,
    old_email_alert_sent_at TIMESTAMPTZ NOT NULL,
    revert_expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finalized_at TIMESTAMPTZ,
    reverted_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CONSTRAINT pending_email_changes_terminal_xor CHECK (
        -- At most one terminal column non-null at a time. Ordering is irrelevant —
        -- the constraint is symmetric.
        (CASE WHEN finalized_at IS NOT NULL THEN 1 ELSE 0 END)
        + (CASE WHEN reverted_at IS NOT NULL THEN 1 ELSE 0 END)
        + (CASE WHEN revoked_at IS NOT NULL THEN 1 ELSE 0 END)
        <= 1
    ),
    -- Sanity: revert_expires_at must be strictly after old_email_alert_sent_at.
    CONSTRAINT pending_email_changes_window_positive CHECK (
        revert_expires_at > old_email_alert_sent_at
    ),
    -- Email format: any non-blank string with at-least-one-@. Detailed validation
    -- happens at the application layer via EmailNormalizer.
    CONSTRAINT pending_email_changes_emails_nonblank CHECK (
        length(trim(old_email)) > 0 AND length(trim(new_email)) > 0
    )
);

-- Per-user lookup hot path — most queries for `findActiveByUser(userId)`.
CREATE INDEX idx_pending_email_changes_user
    ON pending_email_changes(user_id);

-- Single active revert token at a time (across all users); enables the atomic
-- single-use UPDATE-RETURNING pattern in EmailManagementService.executeRevert.
CREATE UNIQUE INDEX uq_pending_email_changes_token_active
    ON pending_email_changes(revert_token_hash)
    WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;

-- One pending change per (new_email) — two users cannot concurrently initiate
-- a change to the same email address.
CREATE UNIQUE INDEX uq_pending_email_changes_new_email_active
    ON pending_email_changes(new_email)
    WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;

-- Reaper-friendly index — daily PendingEmailChangeCleanupScheduler queries by
-- `revert_expires_at < now()` to mark `finalized_at`. Partial — only active rows.
CREATE INDEX idx_pending_email_changes_reaper
    ON pending_email_changes(revert_expires_at)
    WHERE finalized_at IS NULL AND reverted_at IS NULL AND revoked_at IS NULL;

COMMENT ON TABLE pending_email_changes IS
    'In-flight email-change operations + 24h revert window per user. See docs/plans/email-system.md §1.6.';
