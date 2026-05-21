-- Manual rollback for V60 db-review round 2. Not auto-applied.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

-- L3 revert: FKs back to RESTRICT (V1 default).
ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_client_id_fkey,
    ADD CONSTRAINT booking_intents_client_id_fkey
        FOREIGN KEY (client_id) REFERENCES users(id);

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_master_id_fkey,
    ADD CONSTRAINT booking_intents_master_id_fkey
        FOREIGN KEY (master_id) REFERENCES master_profiles(id);

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_converted_booking_id_fkey,
    ADD CONSTRAINT booking_intents_converted_booking_id_fkey
        FOREIGN KEY (converted_booking_id) REFERENCES bookings(id);

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_service_id_fkey,
    ADD CONSTRAINT booking_intents_service_id_fkey
        FOREIGN KEY (service_id) REFERENCES master_services(id);

ALTER TABLE booking_intents
    DROP CONSTRAINT IF EXISTS booking_intents_variant_id_fkey,
    ADD CONSTRAINT booking_intents_variant_id_fkey
        FOREIGN KEY (variant_id) REFERENCES service_variants(id);

-- L1 revert: re-add V1 outbox index.
CREATE INDEX IF NOT EXISTS idx_outbox_unprocessed
    ON outbox_events(created_at)
    WHERE processed_at IS NULL;

-- M5 revert.
DROP INDEX IF EXISTS idx_analytics_events_properties_gin;

-- M3 revert.
ALTER TABLE team_chat_messages
    DROP CONSTRAINT IF EXISTS chk_team_chat_messages_sender_role;
ALTER TABLE team_chat_threads
    DROP CONSTRAINT IF EXISTS chk_team_chat_threads_status;

-- H4 revert.
DROP INDEX IF EXISTS idx_team_chat_reads_last_read_msg;

-- H2 revert: full index (V27 shape).
DROP INDEX IF EXISTS idx_notification_deliveries_outbox_event;
CREATE INDEX IF NOT EXISTS idx_notification_deliveries_outbox_event
    ON notification_deliveries(outbox_event_id);
