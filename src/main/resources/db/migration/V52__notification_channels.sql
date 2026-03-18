-- V52: Email/SMS notification channels — preferences + delivery records

CREATE TABLE user_notification_preferences (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    channel     TEXT NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    enabled     BOOLEAN NOT NULL DEFAULT false,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, channel)
);
CREATE INDEX idx_notif_pref_user ON user_notification_preferences(user_id);

CREATE TABLE notification_deliveries (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    outbox_event_id     UUID NOT NULL,
    user_id             UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    channel             TEXT NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    event_type          TEXT NOT NULL,
    recipient           TEXT NOT NULL,
    status              TEXT NOT NULL DEFAULT 'PENDING'
                        CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'SKIPPED')),
    failure_class       TEXT CHECK (failure_class IN ('TRANSIENT', 'PERMANENT', 'INVALID_RECIPIENT', 'RATE_LIMITED')),
    error_message       TEXT,
    provider_message_id TEXT,
    attempts            INT NOT NULL DEFAULT 0,
    max_attempts        INT NOT NULL DEFAULT 5,
    next_retry_at       TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at             TIMESTAMPTZ,
    failed_at           TIMESTAMPTZ,
    UNIQUE (outbox_event_id, channel, user_id)
);
CREATE INDEX idx_notif_delivery_pending ON notification_deliveries(next_retry_at)
    WHERE status = 'PENDING' AND next_retry_at IS NOT NULL;
CREATE INDEX idx_notif_delivery_user ON notification_deliveries(user_id, created_at DESC);
