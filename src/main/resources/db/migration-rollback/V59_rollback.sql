-- Manual rollback for V59 db-review follow-ups.
--
-- Not auto-applied. Only run if the V59 changes themselves regress
-- something (the V23 TIMESTAMPTZ pattern is well-trodden; the FK SET
-- NULL semantic matches audit_events; the promo_codes Long widening
-- is a no-op for existing data — none of these should need reverting).

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- M2 revert
ALTER TABLE public.promo_codes
    ALTER COLUMN discount_value TYPE INTEGER;

-- C2 revert: FK back to RESTRICT, sender_id NOT NULL again, drop index.
ALTER TABLE public.team_chat_messages
    DROP CONSTRAINT IF EXISTS team_chat_messages_sender_id_fkey;

-- The NOT NULL re-add will fail if there are NULL sender_id rows
-- introduced under V59's relaxed schema. Operator must back-fill
-- (e.g. set sender_id to a sentinel system-user id) before rerunning.
ALTER TABLE public.team_chat_messages
    ALTER COLUMN sender_id SET NOT NULL;

ALTER TABLE public.team_chat_messages
    ADD CONSTRAINT team_chat_messages_sender_id_fkey
    FOREIGN KEY (sender_id) REFERENCES users(id);

DROP INDEX IF EXISTS idx_team_chat_messages_sender_id;

-- C1 revert: TIMESTAMP without TZ. Cast back drops the TZ offset.
ALTER TABLE public.landmarks
    ALTER COLUMN created_at TYPE TIMESTAMP USING created_at AT TIME ZONE 'UTC';
