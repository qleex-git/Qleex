CREATE TABLE alert_incidents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    indicator_name TEXT NOT NULL,
    severity TEXT NOT NULL CHECK (severity IN ('warning', 'critical')),
    current_value BIGINT NOT NULL,
    threshold BIGINT NOT NULL,
    policy_version INT NOT NULL DEFAULT 1,
    started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resolved_at TIMESTAMPTZ,
    last_evaluated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    grace_remaining INT NOT NULL DEFAULT 0,
    notification_sent_at TIMESTAMPTZ,
    notification_attempts INT NOT NULL DEFAULT 0,
    recovery_sent_at TIMESTAMPTZ,
    acknowledged_at TIMESTAMPTZ,
    acknowledged_by UUID REFERENCES users(id)
);

CREATE UNIQUE INDEX idx_alert_incidents_open
    ON alert_incidents(indicator_name) WHERE resolved_at IS NULL;

CREATE INDEX idx_alert_incidents_resolved
    ON alert_incidents(resolved_at) WHERE resolved_at IS NOT NULL;
