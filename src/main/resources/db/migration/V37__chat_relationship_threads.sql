-- V37 — relationship (bookingless) chat threads (2026-06). Batch-2 Increment-4 pair-chat Phase 0.
--
-- Lets a master message an existing client directly from the CRM, NOT tied to a booking. A thread
-- is now EITHER booking-scoped (booking_id set, the existing per-booking chat — unchanged) OR
-- relationship-scoped (booking_id NULL, (master_user_id, client_id) set). Additive: no backfill,
-- existing booking threads keep booking_id and leave the new columns NULL. The schema is inert
-- until the pair-chat feature flag turns it on.
--
-- The existing `booking_chat_threads_booking_id_key UNIQUE (booking_id)` survives DROP NOT NULL:
-- Postgres treats NULLs as distinct, so one-thread-per-booking still holds while many NULL
-- (relationship) rows are allowed.

ALTER TABLE booking_chat_threads ALTER COLUMN booking_id DROP NOT NULL;

ALTER TABLE booking_chat_threads ADD COLUMN master_user_id UUID REFERENCES users (id);
ALTER TABLE booking_chat_threads ADD COLUMN client_id      UUID REFERENCES users (id);

-- One relationship thread per (master, client). Partial → does not constrain booking threads.
CREATE UNIQUE INDEX ux_bct_relationship
    ON booking_chat_threads (master_user_id, client_id)
    WHERE booking_id IS NULL;

-- A thread is exactly one kind: booking-scoped OR relationship-scoped, never neither.
ALTER TABLE booking_chat_threads
    ADD CONSTRAINT ck_bct_scope
    CHECK (booking_id IS NOT NULL OR (master_user_id IS NOT NULL AND client_id IS NOT NULL));

-- FK-backing indexes (project convention: every FK indexed).
CREATE INDEX ix_bct_master_user ON booking_chat_threads (master_user_id) WHERE master_user_id IS NOT NULL;
CREATE INDEX ix_bct_client      ON booking_chat_threads (client_id)      WHERE client_id IS NOT NULL;
