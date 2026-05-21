-- Rollback for V57_06__notification_deliveries_fk_set_null.sql.
-- NOT auto-applied. Apply manually via DBA console if downstream code
-- starts relying on CASCADE behaviour again (none expected — Postbox
-- webhook handler explicitly needs the delivery row to outlive the
-- outbox event).

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

ALTER TABLE notification_deliveries
  DROP CONSTRAINT IF EXISTS notification_deliveries_outbox_event_id_fkey;

ALTER TABLE notification_deliveries
  ADD CONSTRAINT notification_deliveries_outbox_event_id_fkey
  FOREIGN KEY (outbox_event_id) REFERENCES outbox_events(id) ON DELETE CASCADE
  NOT VALID;

ALTER TABLE notification_deliveries
  VALIDATE CONSTRAINT notification_deliveries_outbox_event_id_fkey;
