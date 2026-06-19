-- M3 — message visibility (audience scoping for system cards).
--
-- A booking-request system card is posted to the thread on booking creation but must be
-- MASTER_ONLY (the client never sees it); a review-request prompt is CLIENT_ONLY. Every
-- read path (message list, inbox preview, unread counters) filters by viewer role.

ALTER TABLE public.chat_messages
    ADD COLUMN visibility text NOT NULL DEFAULT 'ALL';

ALTER TABLE public.chat_messages
    ADD CONSTRAINT chat_messages_visibility_check
        CHECK (visibility = ANY (ARRAY['ALL'::text, 'MASTER_ONLY'::text, 'CLIENT_ONLY'::text]));

-- Keeps the scoped-message read filter cheap (the common case visibility='ALL' is the
-- big majority and is served by the existing idx_chat_messages_thread).
CREATE INDEX idx_chat_messages_thread_visibility
    ON public.chat_messages (thread_id, created_at)
    WHERE visibility <> 'ALL';
