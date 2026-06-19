-- M1 — Unified chat inbox: denormalized "last message" cache on booking_chat_threads.
--
-- The inbox lists every thread a user participates in, sorted by most-recent activity,
-- with a short preview. Computing that per-request with a correlated MAX(created_at)
-- subquery + a second fetch is an N+1 / latency trap. Instead we denormalize the last
-- message onto the thread row and maintain it in the same transaction as each insert
-- (ChatService.sendMessage / postSystemMessage). A nightly reconciliation job verifies
-- denorm == truth and self-heals (see ChatThreadDenormReconciler).
--
-- last_message_visibility is forward-compat with M3 (ALL / MASTER_ONLY / CLIENT_ONLY);
-- until M3 ships every message is ALL.

ALTER TABLE public.booking_chat_threads
    ADD COLUMN last_message_at         timestamp with time zone,
    ADD COLUMN last_message_preview    text,
    ADD COLUMN last_message_sender_id  uuid,
    ADD COLUMN last_message_visibility text;

ALTER TABLE public.booking_chat_threads
    ADD CONSTRAINT booking_chat_threads_last_msg_visibility_check
        CHECK (last_message_visibility IS NULL
               OR last_message_visibility = ANY (ARRAY['ALL'::text, 'MASTER_ONLY'::text, 'CLIENT_ONLY'::text]));

-- Backfill from existing messages: the chronologically-latest message per thread.
-- (createdAt is the sort key — message ids are random UUIDv4, never use MAX(id).)
UPDATE public.booking_chat_threads t
SET last_message_at        = m.created_at,
    last_message_preview   = left(m.message, 100),
    last_message_sender_id = m.sender_id,
    last_message_visibility = 'ALL'
FROM (
    SELECT DISTINCT ON (thread_id) thread_id, created_at, message, sender_id
    FROM public.chat_messages
    ORDER BY thread_id, created_at DESC, id DESC
) m
WHERE m.thread_id = t.id;

-- Per-user inbox sort: "my threads, newest activity first".
CREATE INDEX idx_booking_chat_threads_last_message_at
    ON public.booking_chat_threads (last_message_at DESC);
