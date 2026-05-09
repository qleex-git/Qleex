-- I52 Postbox: per-event engagement log (Open / Click / Delivery webhook events).
-- Privacy: only populated when ConsentService.hasConsent(ANALYTICS) is still true at webhook
-- time. The Postbox `transactional-tracked` configuration set already filters at emission;
-- this table is the second layer.
--
-- Retention: 90 days. A scheduled cleanup deletes older rows so the analytics dataset
-- doesn't grow unbounded; aggregate metrics for longer-term trend lines live in DataLens.

CREATE TABLE notification_email_engagement (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    delivery_id         UUID         NOT NULL,
    provider_message_id VARCHAR(128) NOT NULL,
    user_id             UUID         NOT NULL,
    template            VARCHAR(64)  NOT NULL,
    locale              VARCHAR(8)   NOT NULL,
    action              VARCHAR(20)  NOT NULL,
    user_agent_short    VARCHAR(120),
    country_code        VARCHAR(2),
    occurred_at         TIMESTAMPTZ  NOT NULL,
    received_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT notification_email_engagement_action_chk
        CHECK (action IN ('OPEN', 'CLICK', 'DELIVERY'))
);

CREATE INDEX idx_notification_email_engagement_delivery_id
    ON notification_email_engagement (delivery_id);

CREATE INDEX idx_notification_email_engagement_template_action
    ON notification_email_engagement (template, action, occurred_at);

CREATE INDEX idx_notification_email_engagement_received_at
    ON notification_email_engagement (received_at);

COMMENT ON TABLE notification_email_engagement IS
    'Postbox engagement webhook log. Open + Click + Delivery events. Populated only when user has ANALYTICS consent at webhook time. 90-day retention.';
COMMENT ON COLUMN notification_email_engagement.user_agent_short IS
    'Truncated UA string (first 120 chars). NEVER full IP — only IP-derived country_code per legal-full-plan.md retention rule.';
