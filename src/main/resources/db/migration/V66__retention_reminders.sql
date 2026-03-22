-- Retention reminder tracking — extensible for future campaign types
CREATE TABLE retention_reminders (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id               UUID NOT NULL REFERENCES users(id),
    master_id               UUID NOT NULL REFERENCES master_profiles(id),
    service_id              UUID REFERENCES master_services(id),
    trigger_type            TEXT NOT NULL CHECK (trigger_type IN ('SMART_REBOOK')),
    status                  TEXT NOT NULL DEFAULT 'QUEUED'
                            CHECK (status IN ('QUEUED', 'DISPATCHED', 'FAILED', 'SKIPPED')),
    overdue_days            INT NOT NULL,
    predicted_next_visit_at DATE,
    next_slot_at            TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    dispatched_at           TIMESTAMPTZ,
    converted_booking_id    UUID REFERENCES bookings(id),
    converted_at            TIMESTAMPTZ
);

CREATE INDEX idx_retention_reminders_lookup
    ON retention_reminders (client_id, master_id, created_at DESC);
CREATE INDEX idx_retention_reminders_status
    ON retention_reminders (status, created_at);

-- Generic category-level notification opt-outs
CREATE TABLE notification_category_opt_outs (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID NOT NULL REFERENCES users(id),
    category   TEXT NOT NULL CHECK (category IN ('REBOOK_REMINDERS')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, category)
);
