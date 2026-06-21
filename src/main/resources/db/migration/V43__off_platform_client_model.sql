-- V43 — off-platform client model (Tier 1, T1.1) (2026-06-22).
--
-- Lets a master log an off-platform client by NAME ONLY — a STUB user with no auth identity, so it
-- can't sign in — that is later promotable (add a phone → real PHONE identity → REGISTERED) or
-- merged into an existing user. Adds a contact-kind discriminator + stub provenance to `users`.
--
-- Fully additive + backfill-safe: every existing row defaults to REGISTERED, so the current
-- phone-stubs (created by walk-in / seed — they DO carry a PHONE identity) stay REGISTERED and keep
-- authenticating exactly as before. On a fresh DB there are no rows to backfill.
ALTER TABLE users
    ADD COLUMN contact_kind TEXT NOT NULL DEFAULT 'REGISTERED',
    ADD COLUMN created_by_master_id UUID,
    ADD COLUMN stub_phone_e164 TEXT,
    ADD COLUMN merged_into_user_id UUID;

-- enum-as-TEXT: mirror the baseline convention (every enum column carries a CHECK).
ALTER TABLE users
    ADD CONSTRAINT users_contact_kind_check CHECK (contact_kind IN ('REGISTERED', 'STUB'));

-- Provenance of a STUB. SET NULL on master deletion: the stub (and its RESTRICT-protected bookings)
-- must survive — only the "who created it" link is dropped.
ALTER TABLE users
    ADD CONSTRAINT users_created_by_master_id_fkey
        FOREIGN KEY (created_by_master_id) REFERENCES master_profiles(id) ON DELETE SET NULL;

-- Merge tombstone → survivor. SET NULL on survivor deletion (degrade gracefully; the merge audit row
-- retains the full trail).
ALTER TABLE users
    ADD CONSTRAINT users_merged_into_user_id_fkey
        FOREIGN KEY (merged_into_user_id) REFERENCES users(id) ON DELETE SET NULL;

-- Anti-abuse "active stubs per master" cap + the per-master stub listing. Partial: only STUB rows.
CREATE INDEX idx_users_stub_by_master
    ON users (created_by_master_id)
    WHERE contact_kind = 'STUB';

-- Promotion (phone-add) + import dedup match a stub by its recorded E.164 (it has no PHONE identity
-- yet). Partial: only rows that actually carry a stub phone.
CREATE INDEX idx_users_stub_phone_e164
    ON users (stub_phone_e164)
    WHERE stub_phone_e164 IS NOT NULL;

-- Find rows already merged away (excluded from counters / login). Partial: only tombstoned rows.
CREATE INDEX idx_users_merged_into
    ON users (merged_into_user_id)
    WHERE merged_into_user_id IS NOT NULL;
