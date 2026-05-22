-- Wave 1c / audit M16 (pre-step): verify zero `(user_id, category)`
-- duplicates in `notification_category_opt_outs` BEFORE V57_09 adds the
-- UNIQUE constraint.
--
-- Why. UNIQUE constraint ADD is atomic — if even one duplicate pair
-- exists, the ALTER TABLE fails partway through the index build and
-- leaves the table in a less obvious state. A pre-check that raises an
-- actionable EXCEPTION instead surfaces the dedup-required state cleanly
-- with the exact count, so the operator can write a deterministic dedup
-- script before re-running migration.
--
-- Wave 0 check: `docs/audits/2026-05-21-pre-wave-baselines/
-- windows-side-commands.md` documents the same SELECT for operators to
-- run against staging+prod. On empty DBs (current dev/test posture) the
-- check is a no-op.
--
-- Rollback: db/migration-rollback/V57_08_rollback.sql (no-op; DO blocks
-- don't leave schema state to undo).

SET LOCAL statement_timeout = '30s';

DO $$
DECLARE
  duplicate_count INT;
BEGIN
  SELECT COUNT(*) INTO duplicate_count FROM (
    SELECT user_id, category FROM notification_category_opt_outs
    GROUP BY user_id, category HAVING COUNT(*) > 1
  ) sub;

  IF duplicate_count > 0 THEN
    RAISE EXCEPTION
      'V57_08 abort: % duplicate (user_id, category) group(s) in notification_category_opt_outs — manual dedup required before adding UNIQUE constraint (V57_09 will fail). Run the keep-latest DELETE from docs/audits/2026-05-21-pre-wave-baselines/windows-side-commands.md and re-attempt.',
      duplicate_count;
  END IF;
END $$;
