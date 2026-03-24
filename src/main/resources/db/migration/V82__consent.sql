-- Consent preferences per device (anonymous) or user (authenticated)
CREATE TABLE consent_preferences (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    device_id       TEXT NOT NULL,
    user_id         UUID REFERENCES users(id) ON DELETE CASCADE,
    functional      TEXT NOT NULL DEFAULT 'UNDECIDED'
        CHECK (functional IN ('UNDECIDED','GRANTED','DENIED')),
    analytics       TEXT NOT NULL DEFAULT 'UNDECIDED'
        CHECK (analytics IN ('UNDECIDED','GRANTED','DENIED')),
    analytics_mode  TEXT NOT NULL DEFAULT 'OFF'
        CHECK (analytics_mode IN ('OFF','REDUCED','FULL')),
    marketing       TEXT NOT NULL DEFAULT 'UNDECIDED'
        CHECK (marketing IN ('UNDECIDED','GRANTED','DENIED')),
    consent_version INT NOT NULL DEFAULT 0,
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Invariant: analytics must be GRANTED to have non-OFF mode
    CONSTRAINT chk_analytics_mode_consistency
        CHECK (analytics = 'GRANTED' OR analytics_mode = 'OFF')
);

-- One anonymous consent per device
CREATE UNIQUE INDEX uq_consent_device_anon
    ON consent_preferences (device_id) WHERE user_id IS NULL;

-- One consent per authenticated user
CREATE UNIQUE INDEX uq_consent_user
    ON consent_preferences (user_id) WHERE user_id IS NOT NULL;

CREATE INDEX idx_consent_device ON consent_preferences (device_id);

-- Append-only audit log for consent changes
CREATE TABLE consent_audit_log (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    device_id       TEXT NOT NULL,
    user_id         UUID REFERENCES users(id) ON DELETE SET NULL,
    action          TEXT NOT NULL
        CHECK (action IN ('INITIAL','UPDATE','REVOKE_ALL','MERGED_FROM_DEVICE','MERGED_USER_WINS')),
    category        TEXT NOT NULL
        CHECK (category IN ('FUNCTIONAL','ANALYTICS','MARKETING')),
    old_decision    TEXT CHECK (old_decision IN ('UNDECIDED','GRANTED','DENIED')),
    new_decision    TEXT NOT NULL
        CHECK (new_decision IN ('UNDECIDED','GRANTED','DENIED')),
    consent_version INT NOT NULL,
    ip_address      TEXT,
    user_agent      TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_consent_audit_device ON consent_audit_log (device_id);
CREATE INDEX idx_consent_audit_user ON consent_audit_log (user_id) WHERE user_id IS NOT NULL;
CREATE INDEX idx_consent_audit_created ON consent_audit_log (created_at);
