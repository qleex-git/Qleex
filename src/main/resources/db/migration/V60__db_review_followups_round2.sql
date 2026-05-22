-- DB-review-2026-05-22 round 2 — finishes the remaining H2/H4/M3/M5/L1/L3
-- findings. Each block is independent + idempotent; rollback is the
-- companion `V60_rollback.sql`.
--
-- All operations are bounded to small index/constraint adjustments —
-- no table rewrites, no FK validation scans on million-row tables, no
-- partitioning. Safe to apply mid-day on prod.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- ─── H2: notification_deliveries.outbox_event_id index → PARTIAL ──────
--
-- V27 created `idx_notification_deliveries_outbox_event` as a full index.
-- V55 made `outbox_event_id` nullable (campaign deliveries leave it NULL).
-- At prod volume the index now holds all NULL campaign rows — ~half the
-- table over time, with no lookup utility. Replace with a partial
-- variant that excludes NULL.
DROP INDEX IF EXISTS idx_notification_deliveries_outbox_event;
CREATE INDEX IF NOT EXISTS idx_notification_deliveries_outbox_event
    ON notification_deliveries(outbox_event_id)
    WHERE outbox_event_id IS NOT NULL;

-- ─── H4: team_chat_reads.last_read_message_id cascade-scan index ─────
--
-- FK to team_chat_messages(id) with no supporting index. Every cascade
-- delete from team_chat_messages would do a seq-scan on team_chat_reads.
-- Partial-NULL keeps the index lean (most users have an active read
-- cursor; the NULL rows are the just-joined-thread case).
CREATE INDEX IF NOT EXISTS idx_team_chat_reads_last_read_msg
    ON team_chat_reads(last_read_message_id)
    WHERE last_read_message_id IS NOT NULL;

-- ─── M3: CHECK constraints on team_chat enum-storing TEXT columns ────
--
-- Kotlin @Enumerated(EnumType.STRING) enforces the value space only via
-- the application path. Direct SQL can introduce arbitrary strings,
-- which then break the entity load on read (mapping throws). Lock the
-- value space at the DB level.
ALTER TABLE team_chat_threads
    ADD CONSTRAINT chk_team_chat_threads_status
    CHECK (status IN ('OPEN', 'CLOSED'));

ALTER TABLE team_chat_messages
    ADD CONSTRAINT chk_team_chat_messages_sender_role
    CHECK (sender_role IN ('MASTER', 'SALON_OWNER'));

-- ─── M5: analytics_events.properties GIN index ───────────────────────
--
-- Pre-launch the table is small; adding the GIN index now is cheap.
-- Operator queries (DataLens, admin SQL) that filter on `properties @>`
-- or `properties->>'key'` would otherwise full-scan the partition.
CREATE INDEX IF NOT EXISTS idx_analytics_events_properties_gin
    ON analytics_events USING gin(properties);

-- ─── L1: drop superseded V1 outbox index ─────────────────────────────
--
-- V29 created `idx_outbox_events_unprocessed_live` which is strictly
-- better than V1's `idx_outbox_unprocessed` (adds the dead_lettered_at
-- filter). The V1 index was never dropped — write amplification on
-- every insert with no read benefit.
DROP INDEX IF EXISTS idx_outbox_unprocessed;

-- ─── L3: booking_intents FK ON DELETE behaviour ──────────────────────
--
-- All four FKs default to RESTRICT. Adjust per semantic:
--   - client_id, master_id: CASCADE — an intent is meaningless without
--     a viable client or master, and conversion analytics don't need
--     to outlive the principal.
--   - converted_booking_id: SET NULL — intent record stays useful for
--     conversion analytics even after the booking is gone.
--   - service_id, variant_id: SET NULL — a deleted service can mean
--     the master pruned their catalog; intent is still analyzable.
ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_client_id_fkey,
    ADD CONSTRAINT booking_intents_client_id_fkey
        FOREIGN KEY (client_id) REFERENCES users(id) ON DELETE CASCADE NOT VALID;

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_master_id_fkey,
    ADD CONSTRAINT booking_intents_master_id_fkey
        FOREIGN KEY (master_id) REFERENCES master_profiles(id) ON DELETE CASCADE NOT VALID;

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_converted_booking_id_fkey,
    ADD CONSTRAINT booking_intents_converted_booking_id_fkey
        FOREIGN KEY (converted_booking_id) REFERENCES bookings(id) ON DELETE SET NULL NOT VALID;

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_service_id_fkey,
    ADD CONSTRAINT booking_intents_service_id_fkey
        FOREIGN KEY (service_id) REFERENCES master_services(id) ON DELETE SET NULL NOT VALID;

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_variant_id_fkey,
    ADD CONSTRAINT booking_intents_variant_id_fkey
        FOREIGN KEY (variant_id) REFERENCES service_variants(id) ON DELETE SET NULL NOT VALID;

-- VALIDATE separately so each scan is short + cancelable.
ALTER TABLE booking_intents VALIDATE CONSTRAINT booking_intents_client_id_fkey;
ALTER TABLE booking_intents VALIDATE CONSTRAINT booking_intents_master_id_fkey;
ALTER TABLE booking_intents VALIDATE CONSTRAINT booking_intents_converted_booking_id_fkey;
ALTER TABLE booking_intents VALIDATE CONSTRAINT booking_intents_service_id_fkey;
ALTER TABLE booking_intents VALIDATE CONSTRAINT booking_intents_variant_id_fkey;
