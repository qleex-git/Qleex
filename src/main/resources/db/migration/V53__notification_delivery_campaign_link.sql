-- PR-§11.5 B3c — link `notification_deliveries` to its originating campaign.
--
-- Two columns added (both nullable; non-campaign deliveries leave them NULL):
--  * campaign_id        — FK to email_campaigns(id). Used by the Postbox
--                         webhook handler to route bounce/complaint events
--                         back to the campaign for atomic counter increment
--                         + auto-pause threshold check.
--  * campaign_send_id   — FK to email_campaign_sends(id). Used to mark the
--                         specific per-recipient send row as FAILED when
--                         the provider eventually returns a bounce. Without
--                         this link, a bounce only updates the delivery row
--                         and the campaign send row would stay SENT.
--
-- Both have indexes — webhook handler hot-path is `WHERE provider_message_id
-- = ?` (already indexed), but after lookup we need to read the campaign_id
-- and follow it to the campaigns row. The PK + FK index combo handles that
-- without an extra round trip.
--
-- ON DELETE SET NULL: deleting a campaign should NOT cascade-delete the
-- notification_deliveries rows — they remain as historical send audit, with
-- the campaign link nulled out.

ALTER TABLE notification_deliveries
    ADD COLUMN campaign_id UUID NULL REFERENCES email_campaigns(id) ON DELETE SET NULL,
    ADD COLUMN campaign_send_id UUID NULL REFERENCES email_campaign_sends(id) ON DELETE SET NULL;

CREATE INDEX idx_notification_deliveries_campaign_id
    ON notification_deliveries (campaign_id)
    WHERE campaign_id IS NOT NULL;

-- PostgreSQL does NOT auto-create indexes on FK columns. `campaign_send_id`
-- is currently only read via PK lookup on `email_campaign_sends.id` (the
-- AutoPauseService uses `sendRepository.findById`), so the unindexed FK
-- doesn't bite today. But any future `WHERE campaign_send_id = ?` reverse-
-- lookup would full-scan `notification_deliveries` as the table grows —
-- cheap to index now, expensive to add later under contention.
CREATE INDEX idx_notification_deliveries_campaign_send_id
    ON notification_deliveries (campaign_send_id)
    WHERE campaign_send_id IS NOT NULL;
