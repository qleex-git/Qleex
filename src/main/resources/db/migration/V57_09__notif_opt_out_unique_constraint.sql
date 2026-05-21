-- Wave 1c / audit M16: add UNIQUE (user_id, category) on
-- `notification_category_opt_outs`.
--
-- Why. The audit found no constraint preventing duplicate opt-out rows
-- for the same (user, category) pair. Parallel opt-out requests from the
-- same user (multi-tab race, retry-after-503) write duplicates that
-- accumulate over time, deadlock-risk on concurrent INSERTs, and force
-- callers reading "is user opted out of REBOOK_REMINDERS?" to use
-- EXISTS instead of a guaranteed single row.
--
-- Lock posture. ALTER TABLE ADD CONSTRAINT UNIQUE builds a unique btree
-- index under AccessExclusiveLock — proportional to row count. At
-- current scale (low thousands of opt-outs at most) this is sub-second.
-- If the table grows past ~1M rows post-launch, recreate with
-- `CREATE UNIQUE INDEX CONCURRENTLY` first, then
-- `ALTER TABLE ADD CONSTRAINT … USING INDEX`.
--
-- Precondition. V57_08 raised an EXCEPTION if duplicates were present.
-- Reaching this migration means zero duplicates → ALTER succeeds.
--
-- Rollback: db/migration-rollback/V57_09_rollback.sql

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '30s';

ALTER TABLE notification_category_opt_outs
  ADD CONSTRAINT uq_notification_opt_out_user_category
  UNIQUE (user_id, category);

COMMENT ON CONSTRAINT uq_notification_opt_out_user_category
  ON notification_category_opt_outs IS
  'M16 — prevents duplicate opt-out rows for the same (user, category). Audit 2026-05-21.';
