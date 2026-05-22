-- Wave 1a / audit B2: partial index supporting the nightly body-scrub UPDATE
-- on `notification_deliveries`.
--
-- The scrub `UPDATE … WHERE status='SENT' AND sentAt < cutoff …` from
-- NotificationDeliveryRepository (line 99-114) currently seq-scans the table
-- and holds row-level write locks for tens of seconds when row count grows
-- past ~100k. The TODO at line 91 of the repository documents the risk.
--
-- CONCURRENTLY (no AccessExclusiveLock) — safe to run during peak traffic.
-- Partial WHERE clause keeps the index proportional to scrub-eligible rows.
-- Idempotent via IF NOT EXISTS.
--
-- Rollback: db/migration-rollback/V57_01_rollback.sql

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_deliveries_sent_at_scrub
  ON notification_deliveries (sent_at)
  WHERE status = 'SENT' AND sent_at IS NOT NULL;

COMMENT ON INDEX idx_notification_deliveries_sent_at_scrub IS
  'B2 — backs nightly body scrub UPDATE on notification_deliveries (status=SENT, sent_at < cutoff).';
