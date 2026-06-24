-- Master-profile moderation: add the DRAFT state.
--
-- With app.masters.moderation.enabled ON, a newly-created profile now starts in
-- DRAFT (off the moderation queue, not public) and only enters PENDING once it's
-- go-live-ready (active services + schedule + address) — so admins review a
-- substantive profile, never an empty one. Purely additive: existing rows keep
-- their PENDING/APPROVED/REJECTED/BLOCKED status (no backfill); the moderation
-- queue still scans WHERE moderation_status = 'PENDING', so DRAFT never appears.
--
-- The original CHECK (V25) was an inline, auto-named column constraint
-- (master_profiles_moderation_status_check). Drop it by its real name (resolved
-- dynamically so we don't hard-code an assumed name) and re-add it with DRAFT.

-- Drop EVERY check constraint on master_profiles whose definition references
-- moderation_status (a loop, not SELECT INTO — so 0 or >1 matches are handled
-- safely rather than silently dropping just the first row).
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
    CHECK (moderation_status IN ('DRAFT', 'PENDING', 'APPROVED', 'REJECTED', 'BLOCKED'));
