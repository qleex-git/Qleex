-- Push endpoint / device registration (platform-agnostic)
CREATE TABLE push_endpoints (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    platform        TEXT NOT NULL CHECK (platform IN ('WEB', 'IOS', 'ANDROID')),
    provider        TEXT NOT NULL CHECK (provider IN ('WEB_PUSH', 'APNS', 'FCM')),
    endpoint        TEXT NOT NULL,
    p256dh          TEXT,
    auth_secret     TEXT,
    user_agent      TEXT,
    device_label    TEXT,
    status          TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'EXPIRED', 'REVOKED', 'FAILED')),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at    TIMESTAMPTZ,
    last_success_at TIMESTAMPTZ,
    last_failure_at TIMESTAMPTZ,
    failure_count   INT NOT NULL DEFAULT 0,
    UNIQUE (user_id, platform, endpoint)
);
CREATE INDEX idx_push_endpoints_user ON push_endpoints(user_id);
CREATE INDEX idx_push_endpoints_active ON push_endpoints(user_id, status) WHERE status = 'ACTIVE';

-- Per-endpoint delivery tracking
CREATE TABLE push_delivery_attempts (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    delivery_id         UUID NOT NULL REFERENCES notification_deliveries(id) ON DELETE CASCADE,
    push_endpoint_id    UUID NOT NULL REFERENCES push_endpoints(id) ON DELETE CASCADE,
    status              TEXT NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    provider_status     INT,
    failure_class       TEXT CHECK (failure_class IN ('TRANSIENT', 'PERMANENT', 'INVALID_RECIPIENT', 'RATE_LIMITED')),
    error_message       TEXT,
    attempted_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_push_delivery_attempts_delivery ON push_delivery_attempts(delivery_id);

-- Extend CHECK constraints to include PUSH
ALTER TABLE user_notification_preferences
    DROP CONSTRAINT IF EXISTS user_notification_preferences_channel_check;
ALTER TABLE user_notification_preferences
    ADD CONSTRAINT user_notification_preferences_channel_check
    CHECK (channel IN ('EMAIL', 'SMS', 'PUSH'));

ALTER TABLE notification_deliveries
    DROP CONSTRAINT IF EXISTS notification_deliveries_channel_check;
ALTER TABLE notification_deliveries
    ADD CONSTRAINT notification_deliveries_channel_check
    CHECK (channel IN ('EMAIL', 'SMS', 'PUSH'));
