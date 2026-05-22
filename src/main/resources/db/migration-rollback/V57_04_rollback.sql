-- Rollback for V57_04__idx_bookings_aftercare.sql.
-- See V57_01_rollback.sql for invocation guidance.

DROP INDEX CONCURRENTLY IF EXISTS idx_bookings_aftercare;
