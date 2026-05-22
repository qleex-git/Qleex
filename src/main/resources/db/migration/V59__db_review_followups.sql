-- DB-review-2026-05-22 follow-ups (post-audit reconciliation pass).
--
-- Three small targeted fixes from the cross-schema review that ran after
-- Wave 2c landed. None of them block any current code path; all of them
-- close residual issues that show up under future load / deletion paths.
--
-- 1. C1 — landmarks.created_at was bare TIMESTAMP. user_saved_addresses
--    had the same bug, fixed in V23. landmarks was missed in that sweep.
--
-- 2. C2 — team_chat_messages.sender_id FK had no ON DELETE clause
--    (defaults to RESTRICT) and no supporting index. ProfileDeletionFinalizer
--    today only soft-deletes profiles, not the underlying users row, so
--    the RESTRICT doesn't block the existing flow — but any future hard-
--    delete path (152-ФЗ erasure response, GDPR delete) would FK-violate
--    on the first chat-active user. The index is also strictly cheap to
--    add now and avoids an O(N) scan on the cascade.
--
-- 3. M2 — promo_codes.discount_value is INTEGER. For percent-type codes
--    the value is 1..100 (Int is fine). For fixed-type codes the value
--    represents kopecks, where Int caps the discount at ~21,475 RUB.
--    Discount_cap_kopecks (sibling column) was widened in V21; this one
--    was missed. Widening here keeps the money-Long convention coherent
--    across the schema.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- C1 — landmarks.created_at → TIMESTAMPTZ.
-- Existing data is stored as wall-clock without TZ; declare it as UTC
-- (matches V23's user_saved_addresses fix). Seed table, low row count,
-- USING clause is constant cost.
ALTER TABLE public.landmarks
    ALTER COLUMN created_at TYPE TIMESTAMPTZ USING created_at AT TIME ZONE 'UTC';

-- C2 — team_chat_messages.sender_id FK + index.
-- NOT VALID + VALIDATE pattern keeps the rewrite non-blocking on a
-- larger table. Drop the existing FK (RESTRICT default), re-add with
-- SET NULL semantics matching audit_events.actor_id. The sender_id
-- column was NOT NULL — we relax that to NULLABLE so an erased-user
-- chat history is preserved with a null sender. The role column
-- (sender_role) is retained for forensic purposes.
ALTER TABLE public.team_chat_messages
    DROP CONSTRAINT IF EXISTS team_chat_messages_sender_id_fkey;

ALTER TABLE public.team_chat_messages
    ALTER COLUMN sender_id DROP NOT NULL;

ALTER TABLE public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_sender_id_fkey
    FOREIGN KEY (sender_id) REFERENCES users(id) ON DELETE SET NULL
    NOT VALID;

ALTER TABLE public.team_chat_messages
    VALIDATE CONSTRAINT team_chat_messages_sender_id_fkey;

-- Supporting index for the cascade scan + the typical "messages by
-- sender" query path. Partial-NULL filter omitted because most rows
-- carry a sender; the un-partial index keeps cost predictable.
CREATE INDEX IF NOT EXISTS idx_team_chat_messages_sender_id
    ON team_chat_messages(sender_id);

-- M2 — promo_codes.discount_value widen to BIGINT for fixed-type
-- discount kopecks. PERCENT-type values (1..100) fit either way.
ALTER TABLE public.promo_codes
    ALTER COLUMN discount_value TYPE BIGINT;

COMMENT ON COLUMN public.landmarks.created_at IS
    'TIMESTAMPTZ since V59. Bare TIMESTAMP in V18 → V23 timezone-naive sweep missed this seed table.';

COMMENT ON COLUMN public.team_chat_messages.sender_id IS
    'FK to users(id), ON DELETE SET NULL since V59. Nullable to allow 152-ФЗ erasure to land without blocking on chat-message history.';
