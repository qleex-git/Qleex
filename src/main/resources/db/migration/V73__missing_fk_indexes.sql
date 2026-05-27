-- Phase B4 — cover all foreign keys that lacked supporting indexes.
--
-- Audit query (pg_constraint + pg_index) found 19 FKs without an index
-- whose leading column matched the FK column. Without these indexes:
--   - DELETE/UPDATE on the parent row triggers a sequential scan of
--     the child table to check referential integrity;
--   - any join in the FK direction also degrades to seq-scan at scale.
--
-- Tables are still small at launch so non-concurrent CREATE INDEX is
-- safe (locks each table for milliseconds). If a later deploy adds
-- this to a hot table at scale, switch to CREATE INDEX CONCURRENTLY
-- in a manual ops step before merging the migration.

CREATE INDEX IF NOT EXISTS idx_bookings_service_id
    ON bookings (service_id);
CREATE INDEX IF NOT EXISTS idx_booking_services_service_id
    ON booking_services (service_id);
CREATE INDEX IF NOT EXISTS idx_booking_services_variant_id
    ON booking_services (variant_id);
CREATE INDEX IF NOT EXISTS idx_chat_messages_sender_id
    ON chat_messages (sender_id);
CREATE INDEX IF NOT EXISTS idx_client_packages_package_id
    ON client_packages (package_id);
CREATE INDEX IF NOT EXISTS idx_email_campaigns_created_by_user_id
    ON email_campaigns (created_by_user_id);
CREATE INDEX IF NOT EXISTS idx_gift_cards_payment_id
    ON gift_cards (payment_id);
CREATE INDEX IF NOT EXISTS idx_intake_responses_form_id
    ON intake_responses (form_id);
CREATE INDEX IF NOT EXISTS idx_master_portfolio_photos_service_id
    ON master_portfolio_photos (service_id);
CREATE INDEX IF NOT EXISTS idx_master_profiles_salon_id
    ON master_profiles (salon_id);
CREATE INDEX IF NOT EXISTS idx_payment_reconfirmation_intents_saved_payment_method_id
    ON payment_reconfirmation_intents (saved_payment_method_id);
CREATE INDEX IF NOT EXISTS idx_payment_reconfirmation_intents_user_id
    ON payment_reconfirmation_intents (user_id);
CREATE INDEX IF NOT EXISTS idx_push_delivery_attempts_push_endpoint_id
    ON push_delivery_attempts (push_endpoint_id);
CREATE INDEX IF NOT EXISTS idx_retention_reminders_converted_booking_id
    ON retention_reminders (converted_booking_id);
CREATE INDEX IF NOT EXISTS idx_retention_reminders_service_id
    ON retention_reminders (service_id);
CREATE INDEX IF NOT EXISTS idx_service_packages_service_id
    ON service_packages (service_id);
CREATE INDEX IF NOT EXISTS idx_team_chat_messages_booking_ref_id
    ON team_chat_messages (booking_ref_id);
CREATE INDEX IF NOT EXISTS idx_ticket_replies_author_id
    ON ticket_replies (author_id);
CREATE INDEX IF NOT EXISTS idx_waitlist_entries_converted_booking_id
    ON waitlist_entries (converted_booking_id);
