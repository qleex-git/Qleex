-- Rollback for V49__pending_email_changes.sql.
-- NOT picked up by Flyway (lives in db/rollback/, outside the scan path
-- src/main/resources/db/migration/). Operators run it manually.
--
-- Pre-flight: confirm no in-flight rows would be lost:
--   SELECT COUNT(*) FROM pending_email_changes
--    WHERE finalized_at IS NULL AND reverted_at IS NULL AND revoked_at IS NULL;
--
-- Non-zero → users are mid-change-flow. Either let the daily reaper finalize
-- them or wait. Otherwise revert tokens become orphan (user clicks revert link
-- → 404 → identity stuck on the new email forever).
--
-- After running this, also remove the V49 row from `flyway_schema_history` so
-- Flyway will re-apply if you ever re-deploy:
--   DELETE FROM flyway_schema_history WHERE version = '49';

DROP INDEX IF EXISTS idx_pending_email_changes_reaper;
DROP INDEX IF EXISTS uq_pending_email_changes_new_email_active;
DROP INDEX IF EXISTS uq_pending_email_changes_token_active;
DROP INDEX IF EXISTS idx_pending_email_changes_user;
DROP TABLE IF EXISTS pending_email_changes;
