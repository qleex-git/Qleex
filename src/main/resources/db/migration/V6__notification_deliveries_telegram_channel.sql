-- V6 — allow TELEGRAM in notification_deliveries.channel.
--
-- The V1 squash baseline (pg_dump snapshot) captured the channel CHECK as
-- {EMAIL, SMS, PUSH}, but NotificationChannel is {TELEGRAM, EMAIL, SMS, PUSH}
-- and TelegramDeliveryDedup persists a NotificationDelivery row with
-- channel = 'TELEGRAM' (com/qleex/notifications/dedup/TelegramDeliveryDedup.kt).
-- The pre-squash history had TELEGRAM in the constraint; the snapshot dropped it,
-- so the first Telegram delivery-dedup write fails the check constraint in prod.
--
-- Additive + safe: relaxes (widens) an existing CHECK; no data rewrite, no lock
-- beyond the brief ACCESS EXCLUSIVE for the constraint swap on a small table.

ALTER TABLE notification_deliveries
    DROP CONSTRAINT notification_deliveries_channel_check;

ALTER TABLE notification_deliveries
    ADD CONSTRAINT notification_deliveries_channel_check
    CHECK (channel = ANY (ARRAY['TELEGRAM'::text, 'EMAIL'::text, 'SMS'::text, 'PUSH'::text]));
