-- V41 — referential integrity for the denormalised last-message sender (2026-06-21).
--
-- booking_chat_threads.last_message_sender_id (V28 denorm for the inbox "Вы: …" flag) was a raw UUID
-- with no FK, so a hard-deleted user (152-ФЗ erasure) left an orphaned pointer. Add a FK with
-- ON DELETE SET NULL — when the sender is erased the denorm preview is stale anyway, nulling it is
-- correct (and never blocks erasure). No index: the column is only ever compared in-app
-- (lastMessageSenderId == user.id), never used as a SQL filter, so an index would have no consumer.
--
-- Null any pre-existing orphan FIRST so the FK validates on a live DB (the very bug this fixes could
-- already have produced an orphan; on a fresh DB this UPDATE is a no-op).
UPDATE booking_chat_threads
SET last_message_sender_id = NULL
WHERE last_message_sender_id IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id = last_message_sender_id);

ALTER TABLE booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_last_message_sender_id_fkey
    FOREIGN KEY (last_message_sender_id) REFERENCES users (id) ON DELETE SET NULL;
