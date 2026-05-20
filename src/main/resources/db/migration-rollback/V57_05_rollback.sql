-- Rollback for V57_05__idx_alert_incidents_acknowledged_by.sql.
-- See V57_01_rollback.sql for invocation guidance.

DROP INDEX CONCURRENTLY IF EXISTS idx_alert_incidents_acknowledged_by;
