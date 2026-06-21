-- V42 — DB-level guard that an IMAGE chat message carries its attachment key (2026-06-21).
--
-- ChatService thoroughly enforces "IMAGE ⇒ non-empty attachment_object_key" in app code (a blank
-- key throws before the entity is persisted), but it's a single point — a raw insert, fixture, or
-- future code path could create an orphaned IMAGE row (an image bubble with no image). This CHECK is
-- the integrity backstop. Existing rows all satisfy it (app-enforced); on a fresh DB there are none.
ALTER TABLE chat_messages
    ADD CONSTRAINT chk_chat_messages_image_has_key
    CHECK (message_type <> 'IMAGE' OR attachment_object_key IS NOT NULL);
