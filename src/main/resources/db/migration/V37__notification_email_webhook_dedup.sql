-- I52 Postbox: webhook event idempotency table.
-- Cloud Function bridge POSTs Postbox events (Bounce / Complaint / Delivery / Open / Click /
-- Subscription) to /api/v1/internal/webhooks/postbox. Each event carries a deterministic
-- (provider_message_id, event_type, occurred_at) triplet. The webhook controller writes a row
-- here in the SAME transaction that mutates NotificationDelivery / NotificationCategoryOptOut
-- / notification_email_engagement, so a replayed event short-circuits to 204 No Content
-- without re-applying the state change.
--
-- TTL: 7 days. A scheduled cleanup job deletes rows where cleanup_after < now(); Postbox does
-- not redeliver beyond that window.

CREATE TABLE notification_email_webhook_dedup (
    event_key      VARCHAR(256) PRIMARY KEY,
    provider_message_id VARCHAR(128) NOT NULL,
    event_type     VARCHAR(40)  NOT NULL,
    occurred_at    TIMESTAMPTZ  NOT NULL,
    received_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cleanup_after  TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_notification_email_webhook_dedup_cleanup_after
    ON notification_email_webhook_dedup (cleanup_after);

CREATE INDEX idx_notification_email_webhook_dedup_provider_message
    ON notification_email_webhook_dedup (provider_message_id);

COMMENT ON TABLE notification_email_webhook_dedup IS
    'Idempotency log for Postbox webhook events. event_key = "{provider_message_id}:{event_type}:{occurred_at}". 7-day TTL via cleanup_after.';
