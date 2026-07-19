-- Master-profile moderation: add the soft PAUSED state.
--
-- PAUSED is the softer sibling of BLOCKED: an admin hides the master from every
-- public surface (only APPROVED is visible) WITH a reason shown to the master,
-- but WITHOUT cancelling existing bookings and without blocking the account.
--   APPROVED  pause    -> PAUSED    (soft hide; existing bookings survive)
--   PAUSED    unpause  -> APPROVED  (back in the feed)
--
-- Purely additive: no existing row changes status (no backfill). The public
-- catalog/detail/slots already key visibility off moderation_status = 'APPROVED',
-- so PAUSED is hidden without any query change.
--
-- The CHECK constraint on master_profiles.moderation_status was last (re)named by
-- V67 to master_profiles_moderation_status_check. Drop EVERY check constraint on
-- the table whose definition references moderation_status (a loop, resolved
-- dynamically — so we never hard-code an assumed name and 0/>1 matches are safe)
-- then re-add it with PAUSED included. Single transaction, no CONCURRENTLY.

DO $$
DECLARE
    cname text;
BEGIN
    FOR cname IN
        SELECT con.conname
        FROM pg_constraint con
        JOIN pg_class rel ON rel.oid = con.conrelid
        WHERE rel.relname = 'master_profiles'
          AND con.contype = 'c'
          AND pg_get_constraintdef(con.oid) ILIKE '%moderation_status%'
    LOOP
        EXECUTE format('ALTER TABLE master_profiles DROP CONSTRAINT %I', cname);
    END LOOP;
END $$;

ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_moderation_status_check
    CHECK (moderation_status IN ('DRAFT', 'PENDING', 'APPROVED', 'REJECTED', 'BLOCKED', 'PAUSED'));
