-- V44 — DB-review follow-ups (2026-06-22, database-reviewer audit of the squashed baseline + V2..V43).
-- All changes are additive/idempotent. Prod DB is not yet bootstrapped (applies clean); tables are
-- empty so the ALTER/CREATE INDEX statements take no meaningful lock. Each Flyway migration runs in a
-- single transaction; no CONCURRENTLY needed on empty tables (consistent with the baseline's approach).

-- ── C1 — waitlist re-entry after a terminal entry ───────────────────────────────────────────────
-- The original UNIQUE was over ALL statuses, so a CANCELLED/EXPIRED/BOOKED entry for the same
-- (client, master, service, date) permanently blocked re-joining the waitlist. Replace it with a
-- PARTIAL unique covering only the statuses that should block a new join. The application dedup
-- (WaitlistService.addToWaitlist) was widened to match in the same commit.
ALTER TABLE waitlist_entries DROP CONSTRAINT uq_waitlist_client_master_service_date;
CREATE UNIQUE INDEX uq_waitlist_client_master_service_date_active
    ON waitlist_entries (client_id, master_id, service_id, desired_date)
    WHERE status IN ('ACTIVE', 'OFFERED');

-- ── H1 — waitlist_entries.converted_booking_id ON DELETE SET NULL ────────────────────────────────
-- A hard-deleted booking (data purge / 152-ФЗ erasure) should null the reference, not RESTRICT the
-- delete. Mirrors booking_intents.converted_booking_id. The column already has an index
-- (idx_waitlist_entries_converted_booking_id), so the SET NULL lookup is served.
ALTER TABLE waitlist_entries DROP CONSTRAINT waitlist_entries_converted_booking_id_fkey;
ALTER TABLE waitlist_entries
    ADD CONSTRAINT waitlist_entries_converted_booking_id_fkey
    FOREIGN KEY (converted_booking_id) REFERENCES bookings(id) ON DELETE SET NULL;

-- ── H3 — retention_reminders.converted_booking_id ON DELETE SET NULL (same rationale, consistency) ─
ALTER TABLE retention_reminders DROP CONSTRAINT retention_reminders_converted_booking_id_fkey;
ALTER TABLE retention_reminders
    ADD CONSTRAINT retention_reminders_converted_booking_id_fkey
    FOREIGN KEY (converted_booking_id) REFERENCES bookings(id) ON DELETE SET NULL;

-- ── H5 — full index on the waitlist master FK ───────────────────────────────────────────────────
-- The only master_id indexes are PARTIAL (WHERE status='ACTIVE'/'OFFERED'); they don't serve the FK
-- referential-integrity scan when a master_profiles row changes → seq scan on the whole table.
CREATE INDEX idx_waitlist_entries_master_id ON waitlist_entries (master_id);

-- ── M1 — back the booking_chat_threads.last_message_sender_id ON DELETE SET NULL FK with an index ──
-- User erasure must find rows by last_message_sender_id; without an index that's a seq scan.
CREATE INDEX idx_bct_last_message_sender ON booking_chat_threads (last_message_sender_id)
    WHERE last_message_sender_id IS NOT NULL;

-- ── M2 — defence-in-depth CHECK on the moderation reason category ────────────────────────────────
-- master_profiles.moderation_reason_category (V25) is a free-form VARCHAR(40); the app validates
-- against ModerationRejectionCategory but the DB did not. Mirror the baseline's enum-as-TEXT pattern.
ALTER TABLE master_profiles
    ADD CONSTRAINT chk_master_profiles_moderation_reason_category
    CHECK (moderation_reason_category IS NULL OR moderation_reason_category IN (
        'PHOTO_QUALITY', 'STOCK_OR_NOT_OWN_PHOTO', 'CONTACT_INFO_IN_PROFILE',
        'INCOMPLETE_PROFILE', 'WRONG_CATEGORY', 'INAPPROPRIATE_CONTENT',
        'PROHIBITED_OR_UNLICENSED_SERVICE', 'SUSPECTED_FRAUD', 'OTHER'
    ));
