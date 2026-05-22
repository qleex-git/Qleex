-- Wave 1a / audit L7: FK index on alert_incidents.acknowledged_by.
--
-- V1 / V27 establish alert_incidents.acknowledged_by as FK → users(id) without
-- a supporting index. Two issues:
--   1. Cascade DELETE (or just DELETE RESTRICT check) on `users` does a full
--      scan of alert_incidents.
--   2. Forensic query "what incidents did admin X acknowledge" seq-scans.
--
-- Table is small (incident-rate is low), so the immediate prod impact is
-- minimal, but the convention is "every FK gets an index unless the table
-- stays trivially small." Adding now is cheap; deferring later requires
-- prod-scale rehearsal.
--
-- Partial: only index rows where acknowledged_by IS NOT NULL (unacknowledged
-- incidents far outnumber acknowledged ones in healthy systems).
--
-- CONCURRENTLY (no AccessExclusiveLock). Idempotent via IF NOT EXISTS.
--
-- Rollback: db/migration-rollback/V57_05_rollback.sql

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_alert_incidents_acknowledged_by
  ON alert_incidents (acknowledged_by)
  WHERE acknowledged_by IS NOT NULL;

COMMENT ON INDEX idx_alert_incidents_acknowledged_by IS
  'L7 — backs FK alert_incidents.acknowledged_by → users(id); partial excludes unacknowledged rows.';
