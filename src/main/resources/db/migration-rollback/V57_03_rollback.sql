-- Rollback for V57_03__idx_notif_delivery_retryable.sql.
-- See V57_01_rollback.sql for invocation guidance.

DROP INDEX CONCURRENTLY IF EXISTS idx_notification_deliveries_retryable;
