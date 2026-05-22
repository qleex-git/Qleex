-- Rollback for V57_01__idx_notif_delivery_sent_at_scrub.sql.
-- NOT auto-applied — apply manually via DBA console if the index causes
-- planner regression (rare; partial indexes rarely make plans worse).
--
-- DROP CONCURRENTLY = no AccessExclusiveLock; safe under traffic.
-- Per-migration config (executeInTransaction=false) lives in
-- V57_01_rollback.sql.conf alongside.

DROP INDEX CONCURRENTLY IF EXISTS idx_notification_deliveries_sent_at_scrub;
