-- Wave 1b / audit L7 (partial — index landed in V57_05; this finishes the
-- FK posture): change `alert_incidents.acknowledged_by` from default
-- RESTRICT to ON DELETE SET NULL.
--
-- Why. V1 created the FK without an ON DELETE clause, defaulting to
-- NO ACTION (≈ RESTRICT for write checks). Soft-deleting an admin user
-- who once acknowledged an incident currently blocks the user delete
-- with a constraint violation. SET NULL preserves the incident record
-- (audit chain still has the ack action) while letting the user delete
-- proceed.
--
-- Lock posture. Identical to V57_06: NOT VALID + VALIDATE + SET LOCAL
-- timeouts.
--
-- Rollback: db/migration-rollback/V57_07_rollback.sql

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

ALTER TABLE alert_incidents
  DROP CONSTRAINT IF EXISTS alert_incidents_acknowledged_by_fkey;

ALTER TABLE alert_incidents
  ADD CONSTRAINT alert_incidents_acknowledged_by_fkey
  FOREIGN KEY (acknowledged_by) REFERENCES users(id) ON DELETE SET NULL
  NOT VALID;

ALTER TABLE alert_incidents
  VALIDATE CONSTRAINT alert_incidents_acknowledged_by_fkey;
