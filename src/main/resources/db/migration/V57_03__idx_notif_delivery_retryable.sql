-- Wave 1a / audit M13: partial index supporting NotificationDeliveryRetryProcessor
-- read path.
--
-- The retry processor queries
--   WHERE status = 'PENDING'
--     AND next_retry_at <= :now
--     AND attempts < max_attempts
--   ORDER BY next_retry_at
--
-- Existing index `idx_notif_delivery_pending` (V31) covers (status, next_retry_at)
-- but the `attempts < max_attempts` predicate forces a heap re-check on every
-- PENDING row, including those that already hit the cap. Once the table
-- accumulates a long tail of `attempts >= max_attempts` rows (max=5 per row),
-- the planner reads them just to filter them out.
--
-- This partial index includes the `attempts < max_attempts` predicate so the
-- planner can skip exhausted rows entirely.
--
-- CONCURRENTLY (no AccessExclusiveLock). Idempotent via IF NOT EXISTS.
--
-- Rollback: db/migration-rollback/V57_03_rollback.sql

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_notification_deliveries_retryable
  ON notification_deliveries (next_retry_at)
  WHERE status = 'PENDING'
    AND next_retry_at IS NOT NULL
    AND attempts < max_attempts;

COMMENT ON INDEX idx_notification_deliveries_retryable IS
  'M13 — backs NotificationDeliveryRetryProcessor read path; partial excludes exhausted-attempts rows.';
