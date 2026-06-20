-- C2: structured discriminator for SYSTEM chat cards that carry an inline action.
-- Lifecycle cards (request/confirmed/…) leave this NULL and are disambiguated by
-- visibility; the new client-facing auto-cards set REVIEW_REQUEST / REBOOK so the
-- frontend can render the right inline action button without parsing freeform text.
ALTER TABLE chat_messages
    ADD COLUMN system_action TEXT;

ALTER TABLE chat_messages
    ADD CONSTRAINT chat_messages_system_action_check
    CHECK (system_action IS NULL OR system_action IN ('REVIEW_REQUEST', 'REBOOK'));
