-- Wave 1a / audit B2: companion index for the FAILED-row body scrub.
--
-- The same `UPDATE … WHERE status='FAILED' AND failedAt < cutoff …` path
-- exists for permanent-failure rows (different cutoff window). Without this
-- index the nightly scrub re-scans the table for both SENT and FAILED slices.
--
-- CONCURRENTLY (no AccessExclusiveLock). Idempotent via IF NOT EXISTS.
--
-- Rollback: db/migration-rollback/V57_02_rollback.sql

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_deliveries_failed_at_scrub
  ON notification_deliveries (failed_at)
  WHERE status = 'FAILED' AND failed_at IS NOT NULL;

COMMENT ON INDEX idx_notification_deliveries_failed_at_scrub IS
  'B2 — backs nightly body scrub UPDATE on notification_deliveries (status=FAILED, failed_at < cutoff).';
