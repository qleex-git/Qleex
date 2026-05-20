-- Rollback for V57_02__idx_notif_delivery_failed_at_scrub.sql.
-- See V57_01_rollback.sql for invocation guidance.

DROP INDEX CONCURRENTLY IF EXISTS idx_notification_deliveries_failed_at_scrub;
