-- Wave 1b / audit B12: change `notification_deliveries.outbox_event_id` FK
-- behaviour from ON DELETE CASCADE to ON DELETE SET NULL.
--
-- Why. V27 added the FK with CASCADE; V55 made the column nullable for
-- campaign sends. The combination is subtly wrong:
--   - OutboxRetentionPolicy.deleteProcessedOlderThan() trims outbox_events
--     after 30 days.
--   - CASCADE then deletes the matching notification_deliveries rows.
--   - But notification_deliveries is the only authoritative record of WHAT
--     we sent (provider_message_id, sent_at, scrub_state). Webhook Bounce
--     / Complaint events arriving days later for an email send still need
--     to find the delivery row to mark recipient blocklisted.
-- SET NULL preserves the delivery row; the outbox link is severed but
-- correlation via provider_message_id (idx_notification_deliveries_provider_message_id,
-- V43) still works.
--
-- Lock posture. NOT VALID + VALIDATE pattern keeps the AccessExclusiveLock
-- hold time bounded: DROP + ADD CONSTRAINT NOT VALID snap-takes the lock,
-- then VALIDATE runs online with a weaker ShareUpdateExclusiveLock that
-- doesn't block writers. SET LOCAL timeouts fail-fast if a long-running
-- read transaction blocks us beyond the budget.
--
-- Rollback: db/migration-rollback/V57_06_rollback.sql

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

ALTER TABLE notification_deliveries
  DROP CONSTRAINT IF EXISTS notification_deliveries_outbox_event_id_fkey;

ALTER TABLE notification_deliveries
  ADD CONSTRAINT notification_deliveries_outbox_event_id_fkey
  FOREIGN KEY (outbox_event_id) REFERENCES outbox_events(id) ON DELETE SET NULL
  NOT VALID;

-- VALIDATE runs online (ShareUpdateExclusive). On staging-sized data this
-- is sub-second; production-sized data with millions of rows may take
-- minutes — the 60s statement_timeout will surface that.
ALTER TABLE notification_deliveries
  VALIDATE CONSTRAINT notification_deliveries_outbox_event_id_fkey;
