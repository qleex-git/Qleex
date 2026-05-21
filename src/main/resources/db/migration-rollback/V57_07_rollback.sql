-- Rollback for V57_07__alert_incidents_fk_set_null.sql.
-- Restores the original RESTRICT (NO ACTION) behaviour.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

ALTER TABLE alert_incidents
  DROP CONSTRAINT IF EXISTS alert_incidents_acknowledged_by_fkey;

ALTER TABLE alert_incidents
  ADD CONSTRAINT alert_incidents_acknowledged_by_fkey
  FOREIGN KEY (acknowledged_by) REFERENCES users(id)
  NOT VALID;

ALTER TABLE alert_incidents
  VALIDATE CONSTRAINT alert_incidents_acknowledged_by_fkey;
