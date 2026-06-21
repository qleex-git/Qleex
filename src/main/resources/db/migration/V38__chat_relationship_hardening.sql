-- V38 — pair-chat hardening (2026-06). Batch-2 Increment-4 Phase 2.
--
-- Three review-driven tightenings on top of V37, before the pair-chat feature flag turns on:
--
-- 1) inbox_notifications.entity_type CHECK gains CHAT_THREAD (a relationship-chat message deep-links
--    to the thread, not a booking). Also aligns the CHECK with the full NotificationEntityType enum
--    (MASTER/WAITLIST were already enum values but missing from the CHECK).
-- 2) ck_bct_scope made EXCLUSIVE: a thread is booking-scoped XOR relationship-scoped, never a hybrid
--    with both set (the app never writes a hybrid, but the schema should forbid it too).
-- 3) The V37 master_user_id/client_id FKs default to NO ACTION → a user delete (152-ФЗ erasure) would
--    fail while a relationship thread references them. ON DELETE CASCADE matches the existing chat FK
--    pattern (booking_id, thread_id, sender_id all CASCADE) and cleanly removes the thread + its
--    messages/cursors (which cascade from the thread) on erasure. SET NULL is NOT usable here — it
--    would violate ck_bct_scope (a relationship thread needs both participants).

-- 1) entity_type CHECK
ALTER TABLE inbox_notifications DROP CONSTRAINT inbox_notifications_entity_type_check;
ALTER TABLE inbox_notifications
    ADD CONSTRAINT inbox_notifications_entity_type_check
    CHECK (entity_type = ANY (ARRAY['BOOKING', 'TICKET', 'REVIEW', 'PAYMENT', 'MASTER', 'WAITLIST', 'CHAT_THREAD']));

-- 2) exclusive scope
ALTER TABLE booking_chat_threads DROP CONSTRAINT ck_bct_scope;
ALTER TABLE booking_chat_threads
    ADD CONSTRAINT ck_bct_scope
    CHECK (
        (booking_id IS NOT NULL AND master_user_id IS NULL AND client_id IS NULL)
        OR (booking_id IS NULL AND master_user_id IS NOT NULL AND client_id IS NOT NULL)
    );

-- 3) participant FKs → ON DELETE CASCADE (erasure-safe, no CHECK conflict)
ALTER TABLE booking_chat_threads DROP CONSTRAINT booking_chat_threads_master_user_id_fkey;
ALTER TABLE booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_master_user_id_fkey
    FOREIGN KEY (master_user_id) REFERENCES users (id) ON DELETE CASCADE;

ALTER TABLE booking_chat_threads DROP CONSTRAINT booking_chat_threads_client_id_fkey;
ALTER TABLE booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_client_id_fkey
    FOREIGN KEY (client_id) REFERENCES users (id) ON DELETE CASCADE;
