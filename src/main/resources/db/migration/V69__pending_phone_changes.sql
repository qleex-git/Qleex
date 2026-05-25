-- V69 — pending_phone_changes: phone equivalent of V49's pending_email_changes.
-- Stage 3 of plan snazzy-swinging-river.md.
--
-- Mirrors V49 structure (identical state machine + XOR constraint + partial
-- unique indexes) — keeps two parallel subsystems shape-consistent so the
-- service layer can use the same locking + reaper pattern.
--
-- Anchors:
--  * `revert_expires_at` is `old_phone_alert_sent_at + 24h`, NOT `created_at + 24h`.
--    If an attacker delays change-confirm by N hours, they cannot extend the
--    victim's revert window. (User-decision: 24h same as email, see plan.)
--  * Three terminal columns are mutually exclusive (XOR check):
--      - `finalized_at` — the 24h window expired without a revert; identity is
--        now the new phone permanently
--      - `reverted_at` — the user clicked the SMS revert link in time; rolled back
--      - `revoked_at` — support force-revoked (distinct from user revert for
--        forensic separation)
--  * Two partial unique indexes:
--      - one active revert token at a time (atomic single-use UPDATE pattern)
--      - one active row per new_phone (prevents two users targeting the same
--        number concurrently — second insert hits the index and fails)

CREATE TABLE pending_phone_changes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    old_phone TEXT NOT NULL,
    new_phone TEXT NOT NULL,
    revert_token_hash TEXT NOT NULL,
    old_phone_alert_sent_at TIMESTAMPTZ NOT NULL,
    revert_expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finalized_at TIMESTAMPTZ,
    reverted_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    CONSTRAINT pending_phone_changes_terminal_xor CHECK (
        (CASE WHEN finalized_at IS NOT NULL THEN 1 ELSE 0 END)
        + (CASE WHEN reverted_at IS NOT NULL THEN 1 ELSE 0 END)
        + (CASE WHEN revoked_at IS NOT NULL THEN 1 ELSE 0 END)
        <= 1
    ),
    CONSTRAINT pending_phone_changes_window_positive CHECK (
        revert_expires_at > old_phone_alert_sent_at
    ),
    -- Phone format: must be E.164 (`+` followed by digits). Lengths 8..15
    -- cover every valid international format (RU `+79991234567` = 12 chars).
    CONSTRAINT pending_phone_changes_phones_format CHECK (
        old_phone ~ '^\+[1-9][0-9]{6,14}$' AND new_phone ~ '^\+[1-9][0-9]{6,14}$'
    )
);

-- Per-user lookup hot path.
CREATE INDEX idx_pending_phone_changes_user
    ON pending_phone_changes(user_id);

-- Single active revert token at a time across all users — atomic single-use
-- UPDATE-RETURNING pattern in PhoneManagementService.executeRevert.
CREATE UNIQUE INDEX uq_pending_phone_changes_token_active
    ON pending_phone_changes(revert_token_hash)
    WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;

-- One pending change per (new_phone) — concurrency guard against two users
-- racing to claim the same number.
CREATE UNIQUE INDEX uq_pending_phone_changes_new_phone_active
    ON pending_phone_changes(new_phone)
    WHERE reverted_at IS NULL AND finalized_at IS NULL AND revoked_at IS NULL;

-- Reaper-friendly partial index for the daily PendingPhoneChangeCleanupScheduler.
CREATE INDEX idx_pending_phone_changes_reaper
    ON pending_phone_changes(revert_expires_at)
    WHERE finalized_at IS NULL AND reverted_at IS NULL AND revoked_at IS NULL;

COMMENT ON TABLE pending_phone_changes IS
    'In-flight phone-change operations + 24h revert window per user. See plan snazzy-swinging-river.md Stage 3.';
